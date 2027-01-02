package com.theanchor.evidence;

import com.theanchor.AnchorConfig;
import com.theanchor.api.AnchorApiClient;
import com.theanchor.diary.PvmDiaryContractService;
import com.theanchor.model.AnchorModels;
import com.theanchor.service.PartyTracker;
import com.theanchor.service.RulesService;
import java.awt.image.BufferedImage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.client.util.Filepath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Singleton
public class EventPipeline
{
	private static final Logger log = LoggerFactory.getLogger(EventPipeline.class);
	/** Marks a draft whose submission failed for a temporary reason, unlike one the server rejected. */
	static final String SUBMIT_RETRY = "Website unavailable; submission will be retried";
	private static final int MAX_MEMORY_PROOFS = 10;
	private final EventDeduplicator deduplicator = new EventDeduplicator(8_000L);
	private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
	private final Map<String, CompletionGroup> completionGroups = new java.util.HashMap<>();
	private final Set<String> activeRequests = ConcurrentHashMap.newKeySet();
	/** PB screenshots waiting to upload. After a restart or past the limit, the PB is sent without one. */
	private final Map<String, ScreenshotEncoder.Encoded> memoryProofs = Collections.synchronizedMap(
		new LinkedHashMap<String, ScreenshotEncoder.Encoded>()
		{
			@Override protected boolean removeEldestEntry(Map.Entry<String, ScreenshotEncoder.Encoded> eldest)
			{
				return size() > MAX_MEMORY_PROOFS;
			}
		});
	@Inject private Client client;
	@Inject private AnchorConfig config;
	@Inject private ScreenshotService screenshots;
	@Inject private EvidenceStore store;
	@Inject private AnchorApiClient api;
	@Inject private RulesService rules;
	@Inject private PvmDiaryContractService diaryContract;
	@Inject private PartyTracker parties;
	@Inject private ScheduledExecutorService executor;

	public void addListener(Runnable listener) { listeners.add(listener); }
	public void removeListener(Runnable listener) { listeners.remove(listener); }

	public void capture(String type, String dedupeKey, AnchorModels.Source source, List<AnchorModels.Item> items,
		Map<String, Object> details, boolean includeParty)
	{
		capture(type, dedupeKey, source, items, details, includeParty, null);
	}

	public void capture(String type, String dedupeKey, AnchorModels.Source source, List<AnchorModels.Item> items,
		Map<String, Object> details, AnchorModels.Party party)
	{
		capture(type, dedupeKey, source, items, details, party != null, party);
	}

	private void capture(String type, String dedupeKey, AnchorModels.Source source, List<AnchorModels.Item> items,
		Map<String, Object> details, boolean includeParty, AnchorModels.Party party)
	{
		if (client.getLocalPlayer() == null || ("diary".equals(type) && !diaryContract.isEligible(details))) return;
		String account = String.valueOf(client.getAccountHash());
		long now = System.currentTimeMillis();
		if (!deduplicator.accept(account + '|' + type + '|' + dedupeKey, now)) return;
		String groupId = "diary".equals(type)
			? completionGroup(account + '|' + client.getWorld() + '|' + dedupeKey, now) : UUID.randomUUID().toString();
		captureObserved(type, groupId, List.of(type), source, items, details, includeParty, party, null, true, null);
	}

	/** Submits a new PB. Its screenshot goes to the server only and is never written to disk. */
	public void capturePersonalBest(String dedupeKey, Map<String, Object> details, List<String> gameText)
	{
		if (client.getLocalPlayer() == null) return;
		String account = String.valueOf(client.getAccountHash());
		long now = System.currentTimeMillis();
		if (!deduplicator.accept(account + "|personal_best|" + dedupeKey, now)) return;
		captureObserved("personal_best", completionGroup(account + '|' + client.getWorld() + '|' + dedupeKey, now),
			List.of("personal_best"), null, null, details, false, null, null, true, captureProof(gameText));
	}

	public CompletableFuture<BufferedImage> captureProof()
	{
		return captureProof(List.of());
	}

	private CompletableFuture<BufferedImage> captureProof(List<String> gameText)
	{
		CompletableFuture<BufferedImage> proof = new CompletableFuture<>();
		screenshots.captureNextFrame(gameText, proof::complete);
		return proof.completeOnTimeout(null, 5, TimeUnit.SECONDS);
	}

	public void captureObserved(String type, String groupId, List<String> groupTypes, AnchorModels.Source source,
		List<AnchorModels.Item> items, Map<String, Object> details, boolean includeParty, AnchorModels.Party party,
		String rulesVersion, boolean finalizeSubmission, CompletableFuture<BufferedImage> proof)
	{
		Player local = client.getLocalPlayer();
		if (local == null || local.getName() == null || ("diary".equals(type) && !diaryContract.isEligible(details))) return;
		AnchorModels.EventEnvelope envelope = new AnchorModels.EventEnvelope();
		envelope.eventId = UUID.randomUUID().toString();
		envelope.eventType = type;
		envelope.capturedAt = Instant.now().toString();
		envelope.player = new AnchorModels.PlayerIdentity();
		envelope.player.name = local.getName();
		envelope.player.accountHash = String.valueOf(client.getAccountHash());
		envelope.source = source;
		if (items != null) envelope.items.addAll(items);
		if (details != null) envelope.details.putAll(details);
		String partySource = source == null ? null : source.name;
		boolean individualAward = isIndividualAward(type, partySource, details)
			|| ("loot".equals(type) && source != null && "creation".equals(source.type));
		envelope.party = individualAward ? parties.snapshot(partySource, true)
			: party != null ? party : includeParty ? parties.snapshot(partySource, false) : null;
		envelope.rulesVersion = rulesVersion == null || rulesVersion.isBlank() ? rules.current().version : rulesVersion;
		envelope.pluginVersion = AnchorApiClient.PLUGIN_VERSION;
		envelope.context.put("world", client.getWorld());
		envelope.context.put("gameCycle", client.getGameCycle());
		envelope.context.put("submissionGroupId", groupId);
		envelope.context.put("submissionTypes", groupTypes);
		envelope.context.put("independentEntries", true);
		envelope.context.put("finalizeSubmission", finalizeSubmission);

		boolean needsProof = !"personal_best".equals(type);
		CompletableFuture<BufferedImage> image = proof == null ? captureProof() : proof;
		image.thenAcceptAsync(frame -> saveEvidence(envelope, frame, needsProof), executor);
	}

	private void saveEvidence(AnchorModels.EventEnvelope envelope, BufferedImage frame, boolean needsProof)
	{
		try
		{
			EvidenceStore.Record record = null;
			if (frame != null && needsProof)
			{
				try { record = store.save(envelope, frame); }
				catch (java.io.IOException e) { log.error("Could not save proof for event {}", envelope.eventId, e); }
			}
			if (record == null)
			{
				if (frame != null && !needsProof)
				{
					try { memoryProofs.put(envelope.eventId, ScreenshotEncoder.encode(frame)); }
					catch (java.io.IOException e) { log.error("Could not encode screenshot for event {}", envelope.eventId, e); }
				}
				record = store.saveMetadata(envelope);
				if (needsProof)
				{
					record.status = AnchorModels.EventStatus.FAILED;
					record.error = "Screenshot unavailable";
					persist(record);
					return;
				}
			}
			notifyListeners();
			upload(record, false);
		}
		catch (Exception e)
		{
			log.error("Could not save evidence for event {} ({})", envelope.eventId, envelope.eventType, e);
		}
	}

	private synchronized String completionGroup(String key, long now)
	{
		completionGroups.values().removeIf(group -> now - group.observedAt > 4_000L);
		return completionGroups.computeIfAbsent(key, ignored -> new CompletionGroup(now)).id;
	}

	private static final class CompletionGroup
	{
		private final String id = UUID.randomUUID().toString();
		private final long observedAt;

		private CompletionGroup(long observedAt) { this.observedAt = observedAt; }
	}

	public void retryAll()
	{
		// Reading the outbox and the screenshot bytes can be expensive. This method is
		// also called while features are activated from the client thread.
		executor.execute(() ->
		{
			for (EvidenceStore.Record record : store.records())
			{
				if (record.status == AnchorModels.EventStatus.PENDING || record.status == AnchorModels.EventStatus.FAILED
					|| record.status == AnchorModels.EventStatus.UPLOADING) upload(record, true);
				else if (record.status == AnchorModels.EventStatus.DRAFT
					&& (record.error == null || SUBMIT_RETRY.equals(record.error)) && shouldAutoSubmit(record))
					autoSubmit(record);
			}
		});
	}

	public void upload(EvidenceStore.Record record, boolean manual)
	{
		String id = eventId(record);
		if (!activeRequests.add(id)) return;
		EvidenceStore.Record latest = store.record(id);
		if (latest == null || (latest.status != AnchorModels.EventStatus.PENDING
			&& latest.status != AnchorModels.EventStatus.FAILED && latest.status != AnchorModels.EventStatus.UPLOADING))
		{
			activeRequests.remove(id);
			return;
		}
		uploadPending(latest, manual);
	}

	private void uploadPending(EvidenceStore.Record record, boolean manual)
	{
		if (!diaryEligible(record))
		{
			activeRequests.remove(eventId(record));
			return;
		}
		String code = config.authenticationCode() == null ? "" : config.authenticationCode().trim();
		if (code.isEmpty())
		{
			activeRequests.remove(eventId(record));
			log.error("Skipped upload for event {} ({}): no authentication code is configured", eventId(record), eventType(record));
			return;
		}
		record.status = AnchorModels.EventStatus.UPLOADING; record.error = null; record.updatedAt = Instant.now().toString(); persist(record);
		Filepath screenshot;
		try
		{
			screenshot = "personal_best".equals(eventType(record)) ? null : store.screenshot(record);
			if (!"personal_best".equals(eventType(record)) && (screenshot == null || !screenshot.isFile()))
				throw new java.io.IOException("Screenshot unavailable");
		}
		catch (java.io.IOException | IllegalArgumentException e)
		{
			record.status = AnchorModels.EventStatus.FAILED;
			record.error = "Screenshot unavailable";
			persist(record);
			activeRequests.remove(eventId(record));
			return;
		}
		AnchorApiClient.ResultCallback<AnchorModels.EventResponse> uploaded = result ->
		{
			if (result.isSuccessful() && result.value != null && result.value.submissionId != null)
			{
				record.submissionId = result.value.submissionId; record.status = parseStatus(result.value.status);
				record.error = validationSummary(result.value.validationMessages);
				record.retryCount = 0;
				memoryProofs.remove(eventId(record));
			}
			else
			{
				record.status = AnchorModels.EventStatus.FAILED;
				record.error = result.error == null ? "Empty server response" : result.error;
				record.retryCount++;
				log.error("Evidence upload failed for event {} ({}): HTTP {}, error={}, retry={}, manual={}",
					eventId(record), eventType(record), result.statusCode, record.error, record.retryCount, manual);
				if (!manual && result.isRetryable() && record.retryCount <= 5)
				{
					long delay = Math.min(300, 5L << Math.min(6, record.retryCount));
					executor.schedule(() -> upload(record, false), delay, TimeUnit.SECONDS);
				}
			}
			record.updatedAt = Instant.now().toString(); persist(record);
			activeRequests.remove(eventId(record));
			if (record.status == AnchorModels.EventStatus.DRAFT && shouldAutoSubmit(record)
				&& (result.value.validationMessages == null || result.value.validationMessages.stream()
					.noneMatch(message -> message != null && "error".equalsIgnoreCase(message.severity)))) autoSubmit(record);
		};
		ScreenshotEncoder.Encoded memoryProof = memoryProofs.get(eventId(record));
		if (memoryProof != null) api.uploadEvent(record.metadata, memoryProof.bytes, memoryProof.format, uploaded);
		else api.uploadEvent(record.metadata, screenshot, record.format, uploaded);
	}

	private boolean shouldAutoSubmit(EvidenceStore.Record record)
	{
		if (!config.autoSubmitEnabled() || record == null || record.metadata == null
			|| record.metadata.context == null) return false;
		String type = record.metadata.eventType;
		if ("loot".equals(type))
		{
			// Loot is automatic only when explicitly marked as valuable and the
			// captured encounter was unambiguously solo. Do not let the legacy
			// finalizeSubmission flag auto-submit team loot.
			if (record.metadata.details == null
				|| !Boolean.TRUE.equals(record.metadata.details.get("autoSubmit"))
				|| record.metadata.party == null) return false;
			return record.metadata.party.detectedPartySize == 1
				&& record.metadata.party.submittedPartySize == 1
				&& "high".equals(record.metadata.party.confidence);
		}
		if ("personal_best".equals(type) || "diary".equals(type) || "collection_log".equals(type))
			return record.metadata.details != null
				&& Boolean.TRUE.equals(record.metadata.details.get("autoSubmit"));
		Object finalizeSubmission = record.metadata.context.get("finalizeSubmission");
		return Boolean.TRUE.equals(finalizeSubmission)
			|| "true".equalsIgnoreCase(String.valueOf(finalizeSubmission));
	}

	private static boolean isIndividualAward(String type, String sourceName, Map<String, Object> details)
	{
		// Every pet is awarded to the individual player, regardless of activity.
		if ("pet".equals(type) || ("bingo".equals(type) && value(details, "petName") != null))
			return true;
		if (!("loot".equals(type) || "bingo".equals(type)) || details == null) return false;
		return Boolean.TRUE.equals(details.get("individualAward"))
			|| PartyTracker.isIndividualRaidReward(sourceName, value(details, "itemName"));
	}

	private static String value(Map<String, Object> details, String key)
	{
		Object value = details == null ? null : details.get(key);
		return value == null ? null : String.valueOf(value);
	}

	private void autoSubmit(EvidenceStore.Record record)
	{
		AnchorModels.Party party = record.metadata.party;
		updateAndSubmit(record, party == null ? 1 : party.submittedPartySize,
			party == null ? 0 : party.submittedClanMemberCount,
			party == null ? 0 : party.submittedNonClanMemberCount,
			party == null ? List.of() : party.submittedMembers, "");
	}

	public void updateAndSubmit(EvidenceStore.Record record, int partySize, int clanMembers, int nonClanMembers,
		List<AnchorModels.PartyMember> partyMembers, String notes)
	{
		String id = eventId(record);
		if (!activeRequests.add(id)) return;
		EvidenceStore.Record latest = store.record(id);
		if (latest == null || latest.status != AnchorModels.EventStatus.DRAFT)
		{
			activeRequests.remove(id);
			return;
		}
		submitDraft(latest, partySize, clanMembers, nonClanMembers, partyMembers, notes);
	}

	private void submitDraft(EvidenceStore.Record record, int partySize, int clanMembers, int nonClanMembers,
		List<AnchorModels.PartyMember> partyMembers, String notes)
	{
		if (!diaryEligible(record))
		{
			activeRequests.remove(eventId(record));
			return;
		}
		if ("diary".equals(eventType(record))
			&& ((Number) record.metadata.details.get("teamSize")).intValue() != partySize)
		{
			record.error = "Party size must match the observed diary activity";
			persist(record);
			activeRequests.remove(eventId(record));
			return;
		}
		if (record.submissionId == null)
		{
			record.error = "Submission ID is unavailable; retry the upload";
			log.error("Could not submit event {}: submission ID is unavailable", eventId(record));
			persist(record);
			activeRequests.remove(eventId(record));
			return;
		}
		int size = Math.max(1, partySize);
		int clan = Math.max(0, Math.min(size, clanMembers));
		int nonClan = Math.max(0, Math.min(size - clan, nonClanMembers));
		List<AnchorModels.PartyMember> members = copyPartyMembers(partyMembers);
		if (record.metadata.party != null)
		{
			record.metadata.party.submittedPartySize = size;
			record.metadata.party.submittedClanMemberCount = clan;
			record.metadata.party.submittedNonClanMemberCount = nonClan;
			record.metadata.party.submittedMembers = members;
		}
		record.status = AnchorModels.EventStatus.UPLOADING;
		record.error = null;
		persist(record);
		api.updateSubmission(record.submissionId, size, clan, nonClan, members, notes == null ? "" : notes, patched ->
		{
			if (!patched.isSuccessful())
			{
				record.status = AnchorModels.EventStatus.DRAFT;
				record.error = patched.error;
				log.error("Submission update failed for event {} (submission {}): HTTP {}, error={}",
					eventId(record), record.submissionId, patched.statusCode, patched.error);
				persist(record);
				activeRequests.remove(eventId(record));
				retrySubmit(record, patched.isRetryable());
				return;
			}
			if (patched.value != null && patched.value.get("status") instanceof String
				&& !"draft".equalsIgnoreCase((String) patched.value.get("status")))
			{
				record.status = parseStatus((String) patched.value.get("status"));
				persist(record);
				activeRequests.remove(eventId(record));
				return;
			}
			if (!diaryEligible(record))
			{
				activeRequests.remove(eventId(record));
				return;
			}
			api.submit(record.submissionId, submitted ->
			{
				if (submitted.isSuccessful() && submitted.value != null && submitted.value.get("status") instanceof String)
				{
					record.status = parseStatus((String) submitted.value.get("status"));
					record.error = null;
				}
				else
				{
					record.status = AnchorModels.EventStatus.DRAFT;
					record.error = submitted.error == null ? "Empty server response" : submitted.error;
					log.error("Submission failed for event {} (submission {}): HTTP {}, error={}",
						eventId(record), record.submissionId, submitted.statusCode, submitted.error);
				}
				persist(record);
				activeRequests.remove(eventId(record));
				retrySubmit(record, submitted.isRetryable());
			});
		});
	}

	private void retrySubmit(EvidenceStore.Record record, boolean temporaryFailure)
	{
		if (!temporaryFailure || !shouldAutoSubmit(record)) return;
		record.error = SUBMIT_RETRY;
		record.retryCount++;
		persist(record);
		if (record.retryCount > 5) return;
		executor.schedule(() -> autoSubmit(record), Math.min(300, 5L << record.retryCount), TimeUnit.SECONDS);
	}

	public void refreshStatuses(String playerName)
	{
		if (playerName == null || playerName.isBlank()) return;
		api.getSubmissions(playerName, result ->
		{
			if (!result.isSuccessful() || result.value == null)
			{
				log.error("Could not refresh submissions: HTTP {}, error={}", result.statusCode,
					result.error == null ? "empty server response" : result.error);
				return;
			}
			List<EvidenceStore.Record> records = store.records();
			for (AnchorModels.SubmissionSummary summary : result.value)
			{
				for (EvidenceStore.Record record : records)
				{
					if (!activeRequests.contains(eventId(record)) && ((summary.eventId != null && summary.eventId.equals(record.metadata.eventId))
						|| (summary.submissionId != null && summary.submissionId.equals(record.submissionId))))
					{
						record.submissionId = summary.submissionId;
						AnchorModels.EventStatus status = parseStatus(summary.status);
						String validationError = validationSummary(summary.validationMessages);
						if (status != record.status || validationError != null) record.error = validationError;
						record.status = status;
						persist(record);
					}
				}
			}
		});
	}

	private boolean diaryEligible(EvidenceStore.Record record)
	{
		if (!"diary".equals(eventType(record)) || diaryContract.isEligible(record.metadata.details)) return true;
		// Still loading: leave the record as it is so the retry after loading can send it.
		if (!diaryContract.isLoaded()) return false;
		record.status = record.submissionId == null ? AnchorModels.EventStatus.FAILED : AnchorModels.EventStatus.DRAFT;
		record.error = "Diary result does not meet the current requirements";
		persist(record);
		return false;
	}

	private void persist(EvidenceStore.Record record)
	{
		try { store.updateRecord(record); }
		catch (Exception e) { log.error("Could not persist event {} ({})", eventId(record), eventType(record), e); }
		notifyListeners();
	}
	private void notifyListeners() { for (Runnable listener : listeners) listener.run(); }

	private static List<AnchorModels.PartyMember> copyPartyMembers(List<AnchorModels.PartyMember> source)
	{
		List<AnchorModels.PartyMember> copy = new ArrayList<>();
		if (source == null) return copy;
		for (AnchorModels.PartyMember member : source)
		{
			if (member == null) continue;
			AnchorModels.PartyMember value = new AnchorModels.PartyMember();
			value.name = member.name == null ? "" : member.name.trim();
			value.clanMember = member.clanMember;
			copy.add(value);
		}
		return copy;
	}

	private static String eventId(EvidenceStore.Record record) { return record == null || record.metadata == null ? "unknown" : record.metadata.eventId; }
	private static String eventType(EvidenceStore.Record record) { return record == null || record.metadata == null ? "unknown" : record.metadata.eventType; }
	private static String validationSummary(List<AnchorModels.ValidationMessage> messages)
	{
		if (messages == null || messages.isEmpty()) return null;
		return messages.stream().filter(java.util.Objects::nonNull)
			.map(message -> (message.field == null || message.field.isBlank() ? "" : message.field + ": ")
				+ (message.message == null ? "Validation failed" : message.message))
			.collect(java.util.stream.Collectors.joining(" "));
	}
	private static AnchorModels.EventStatus parseStatus(String status)
	{
		if (status == null) return AnchorModels.EventStatus.DRAFT;
		try { return AnchorModels.EventStatus.valueOf(status.toUpperCase(java.util.Locale.ROOT)); }
		catch (IllegalArgumentException e) { return AnchorModels.EventStatus.DRAFT; }
	}
}

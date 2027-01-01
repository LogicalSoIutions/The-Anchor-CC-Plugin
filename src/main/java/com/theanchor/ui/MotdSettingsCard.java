package com.theanchor.ui;

import com.theanchor.service.MotdService;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

/** Settings tab card that un-mutes the message of the day. */
final class MotdSettingsCard extends JPanel
{
	private static final DateTimeFormatter UNTIL = DateTimeFormatter.ofPattern("EEE, MMM d, h:mm a", Locale.ENGLISH);
	private final MotdService motds;
	final JLabel state = new JLabel();
	final JButton undo;

	MotdSettingsCard(MotdService motds)
	{
		this.motds = motds;
		setLayout(new BorderLayout());
		setOpaque(false);
		setAlignmentX(Component.LEFT_ALIGNMENT);
		setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
		JPanel card = AnchorTheme.surface();
		JLabel heading = new JLabel("Message of the Day");
		heading.setFont(AnchorTheme.font(Font.BOLD, 13));
		heading.setForeground(java.awt.Color.WHITE);
		state.setFont(AnchorTheme.font(Font.PLAIN, 11));
		state.setForeground(AnchorTheme.MUTED);
		undo = AnchorPanel.actionButton("Un-mute", true);
		undo.setAlignmentX(Component.LEFT_ALIGNMENT);
		undo.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
		undo.addActionListener(e -> motds.showAgain());
		card.add(heading);
		card.add(Box.createVerticalStrut(4));
		card.add(state);
		card.add(Box.createVerticalStrut(8));
		card.add(undo);
		add(card, BorderLayout.CENTER);
		motds.addListener(() -> SwingUtilities.invokeLater(this::refresh));
		refresh();
	}

	private void refresh()
	{
		MotdService.Dismissal dismissal = motds.dismissal();
		boolean closed = dismissal != null && dismissal.until == null;
		state.setText(dismissal == null ? "Nothing is muted"
			: closed ? "Closed until you log out"
			: "Muted until " + UNTIL.format(dismissal.until.atZone(motds.clock().getZone())));
		undo.setText(closed ? "Show again" : "Un-mute");
		undo.setVisible(dismissal != null);
	}
}

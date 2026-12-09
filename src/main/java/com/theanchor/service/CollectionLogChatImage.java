package com.theanchor.service;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.annotation.Nullable;
import javax.imageio.ImageIO;
import lombok.Value;
import net.runelite.api.IndexedSprite;
import net.runelite.client.util.Text;

/** Captures the locally rendered item sprites in RuneProfile collection-log replies. */
final class CollectionLogChatImage
{
	private static final Pattern IMAGE = Pattern.compile("<img=(\\d{1,8})>");
	private static final Pattern COUNT = Pattern.compile("(?:^|\\s)x([0-9][0-9,]*)$");
	private static final int MAX_ITEMS = 120;
	private static final int MAX_PNG_BYTES = 196_608;
	private static final int CELL_WIDTH = 108;
	private static final int CELL_HEIGHT = 68;

	private CollectionLogChatImage() {}

	@Nullable
	static Result capture(String formatted, IndexedSprite[] icons)
	{
		if (formatted == null || icons == null) return null;
		Matcher tags = IMAGE.matcher(formatted);
		if (!tags.find()) return null;

		String summary = plainText(formatted.substring(0, tags.start())).replaceFirst(":$", "").trim();
		if (summary.isEmpty()) return null;
		List<Item> items = new ArrayList<>();
		boolean hasNext;
		do
		{
			int id = Integer.parseInt(tags.group(1));
			if (id >= icons.length || items.size() == MAX_ITEMS) return null;
			BufferedImage image = copySprite(icons[id]);
			if (image == null) return null;
			int end = tags.end();
			hasNext = tags.find();
			String label = plainText(formatted.substring(end, hasNext ? tags.start() : formatted.length()));
			Matcher count = COUNT.matcher(label);
			items.add(count.find() ? new Item(image, label.substring(0, count.start()).trim(), count.group(1))
				: new Item(image, label, ""));
		}
		while (hasNext);

		try (ByteArrayOutputStream png = new ByteArrayOutputStream())
		{
			if (!ImageIO.write(render(items), "png", png) || png.size() > MAX_PNG_BYTES) return null;
			return new Result(summary, Base64.getEncoder().encodeToString(png.toByteArray()));
		}
		catch (IOException e)
		{
			return null;
		}
	}

	private static String plainText(String text)
	{
		return Text.unescapeJagex(text).replace('\u00a0', ' ').trim();
	}

	@Nullable
	private static BufferedImage copySprite(IndexedSprite sprite)
	{
		if (sprite == null) return null;
		int width = sprite.getWidth();
		int height = sprite.getHeight();
		byte[] indices = sprite.getPixels();
		int[] palette = sprite.getPalette();
		if (width < 1 || width > 64 || height < 1 || height > 64 || indices == null
			|| indices.length < width * height || palette == null) return null;

		int[] pixels = new int[width * height];
		for (int index = 0; index < pixels.length; index++)
		{
			int color = Byte.toUnsignedInt(indices[index]);
			if (color > 0 && color < palette.length) pixels[index] = 0xff000000 | palette[color];
		}
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
		image.setRGB(0, 0, width, height, pixels, 0, width);
		return image;
	}

	private static BufferedImage render(List<Item> items)
	{
		int columns = Math.min(items.size(), 6);
		int rows = (items.size() + columns - 1) / columns;
		BufferedImage grid = new BufferedImage(columns * CELL_WIDTH, rows * CELL_HEIGHT, BufferedImage.TYPE_INT_RGB);
		Graphics2D graphics = grid.createGraphics();
		try
		{
			graphics.setColor(new Color(0x1e1f22));
			graphics.fillRect(0, 0, grid.getWidth(), grid.getHeight());
			graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
			graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
			graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
			for (int index = 0; index < items.size(); index++)
			{
				int x = index % columns * CELL_WIDTH;
				int y = index / columns * CELL_HEIGHT;
				Item item = items.get(index);
				Graphics2D cell = (Graphics2D) graphics.create(x, y, CELL_WIDTH, CELL_HEIGHT);
				try
				{
					cell.setColor(new Color(0x2b2d31));
					cell.fillRoundRect(3, 3, CELL_WIDTH - 6, CELL_HEIGHT - 6, 8, 8);
					double scale = Math.min(40.0 / item.icon.getWidth(), 34.0 / item.icon.getHeight());
					int width = Math.max(1, (int) (item.icon.getWidth() * scale));
					int height = Math.max(1, (int) (item.icon.getHeight() * scale));
					cell.drawImage(item.icon, (CELL_WIDTH - width) / 2, 7, width, height, null);
					if (!item.count.isEmpty())
					{
						cell.setColor(new Color(0xf7d774));
						cell.drawString("×" + item.count, 9, 48);
					}
					if (!item.name.isEmpty())
					{
						cell.setColor(new Color(0xdbdee1));
						cell.drawString(item.name, 9, 61);
					}
				}
				finally
				{
					cell.dispose();
				}
			}
		}
		finally
		{
			graphics.dispose();
		}
		return grid;
	}

	@Value
	static class Result
	{
		String summary;
		String png;
	}

	@Value
	private static class Item
	{
		BufferedImage icon;
		String name;
		String count;
	}
}

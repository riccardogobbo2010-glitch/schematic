package it.schembuilder;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Util;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * GUI per gestire le schematiche: trascina i file nella finestra del gioco, oppure "Sfoglia...",
 * oppure scegli dalla lista della cartella schematics.
 */
public final class SchemScreen extends Screen {
	private static final int PER_PAGE = 6;
	private List<Path> files = new ArrayList<>();
	private int page;
	private String status = "Trascina qui un file .litematic / .schem oppure scegline uno";

	public SchemScreen() {
		super(Text.literal("SchemBuilder"));
	}

	@Override
	protected void init() {
		refreshFiles();
		int cx = width / 2;
		int y = 40;

		int from = page * PER_PAGE;
		for (int i = from; i < Math.min(files.size(), from + PER_PAGE); i++) {
			Path p = files.get(i);
			addDrawableChild(ButtonWidget.builder(Text.literal(p.getFileName().toString()), b -> {
				status = SchemBuilderClient.load(p) ? "Caricata: " + p.getFileName() : "Errore nel caricamento";
			}).dimensions(cx - 120, y, 240, 20).build());
			y += 22;
		}

		int pagesY = 40 + PER_PAGE * 22 + 2;
		addDrawableChild(ButtonWidget.builder(Text.literal("<"), b -> { if (page > 0) { page--; clearAndInit(); } })
				.dimensions(cx - 120, pagesY, 30, 20).build());
		addDrawableChild(ButtonWidget.builder(Text.literal(">"), b -> {
			if ((page + 1) * PER_PAGE < files.size()) { page++; clearAndInit(); }
		}).dimensions(cx + 90, pagesY, 30, 20).build());

		int by = pagesY + 28;
		addDrawableChild(ButtonWidget.builder(Text.literal("Sfoglia..."), b -> browse())
				.dimensions(cx - 120, by, 118, 20).build());
		addDrawableChild(ButtonWidget.builder(Text.literal("Apri cartella"), b -> {
			try { Files.createDirectories(SchemBuilderClient.schematicsDir()); } catch (IOException ignored) {}
			Util.getOperatingSystem().open(SchemBuilderClient.schematicsDir());
		}).dimensions(cx + 2, by, 118, 20).build());

		by += 24;
		addDrawableChild(ButtonWidget.builder(Text.literal("Imposta origine (mirino)"), b -> { close(); SchemBuilderClient.setOrigin(); })
				.dimensions(cx - 120, by, 240, 20).build());
		by += 24;
		addDrawableChild(ButtonWidget.builder(Text.literal("Materiali"), b -> SchemBuilderClient.materials())
				.dimensions(cx - 120, by, 76, 20).build());
		addDrawableChild(ButtonWidget.builder(Text.literal("AVVIA"), b -> {
			close();
			SchemBuilderClient.start();
		}).dimensions(cx - 40, by, 76, 20).build());
		addDrawableChild(ButtonWidget.builder(Text.literal("STOP"), b ->
				SchemBuilderClient.BUILDER.stop(MinecraftClient.getInstance(), "interrotto dall'utente"))
				.dimensions(cx + 44, by, 76, 20).build());

		addDrawableChild(ButtonWidget.builder(Text.literal("Chiudi"), b -> close())
				.dimensions(cx - 50, by + 28, 100, 20).build());
	}

	private void refreshFiles() {
		Path dir = SchemBuilderClient.schematicsDir();
		files = new ArrayList<>();
		try {
			Files.createDirectories(dir);
			try (Stream<Path> s = Files.list(dir)) {
				s.filter(p -> {
					String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
					return n.endsWith(".litematic") || n.endsWith(".schem");
				}).sorted().forEach(files::add);
			}
		} catch (IOException e) {
			status = "Impossibile leggere la cartella: " + e.getMessage();
		}
		if (page * PER_PAGE >= files.size()) page = 0;
	}

	private void browse() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			PointerBuffer filters = stack.mallocPointer(2);
			filters.put(stack.UTF8("*.litematic")).put(stack.UTF8("*.schem")).flip();
			String res = TinyFileDialogs.tinyfd_openFileDialog("Scegli una schematica", null, filters, "Schematiche", false);
			if (res != null) importFile(Path.of(res));
		} catch (Throwable t) {
			status = "Finestra file non disponibile: trascina il file nel gioco";
		}
	}

	private void importFile(Path src) {
		String n = src.getFileName().toString().toLowerCase(Locale.ROOT);
		if (!n.endsWith(".litematic") && !n.endsWith(".schem")) {
			status = "Formato non supportato: " + src.getFileName();
			return;
		}
		try {
			Path dir = SchemBuilderClient.schematicsDir();
			Files.createDirectories(dir);
			Path dst = dir.resolve(src.getFileName().toString());
			if (!src.toAbsolutePath().normalize().equals(dst)) Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
			status = SchemBuilderClient.load(dst) ? "Caricata: " + dst.getFileName() : "Errore nel caricamento";
			clearAndInit();
		} catch (IOException e) {
			status = "Errore copia file: " + e.getMessage();
		}
	}

	/** Chiamato da Minecraft quando trascini file sulla finestra. */
	@Override
	public void onFilesDropped(List<Path> paths) {
		for (Path p : paths) importFile(p);
	}

	@Override
	public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
		super.render(ctx, mouseX, mouseY, delta);
		ctx.drawCenteredTextWithShadow(textRenderer, title, width / 2, 14, 0xFFFFFFFF);
		Schematic s = SchemBuilderClient.loaded;
		String cur = s == null ? "Nessuna schematica caricata"
				: s.name() + "  (" + s.sx() + "x" + s.sy() + "x" + s.sz() + ", " + s.blocks().size() + " blocchi)";
		ctx.drawCenteredTextWithShadow(textRenderer, Text.literal(cur), width / 2, 26, 0xFFAAFFAA);
		ctx.drawCenteredTextWithShadow(textRenderer, Text.literal(status), width / 2, height - 20, 0xFFCCCCCC);
	}
}

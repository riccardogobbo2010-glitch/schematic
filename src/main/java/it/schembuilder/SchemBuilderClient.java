package it.schembuilder;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.item.Item;
import net.minecraft.text.Text;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Path;
import java.util.Map;

public final class SchemBuilderClient implements ClientModInitializer {
	public static final Builder BUILDER = new Builder();
	public static Schematic loaded;
	private static boolean openGui;
	public static BlockPos customOrigin;

	@Override
	public void onInitializeClient() {
		Config.load();

		KeyBinding.Category category = KeyBinding.Category.create(Identifier.of("schembuilder", "main"));
		KeyBinding stopKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
				"key.schembuilder.stop", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_K, category));
		KeyBinding guiKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
				"key.schembuilder.gui", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G, category));

		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			while (stopKey.wasPressed()) BUILDER.stop(mc, "interrotto dall'utente");
			while (guiKey.wasPressed()) openGui = true;
			if (openGui && mc.currentScreen == null) {
				openGui = false;
				mc.setScreen(new SchemScreen());
			}
			BUILDER.tick(mc);
		});

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
			dispatcher.register(ClientCommandManager.literal("schem")
				.then(ClientCommandManager.literal("gui").executes(ctx -> { openGui = true; return 1; }))
				.then(ClientCommandManager.literal("load")
					.then(ClientCommandManager.argument("file", StringArgumentType.greedyString()).executes(ctx -> {
						Path dir = schematicsDir();
						Path p = dir.resolve(StringArgumentType.getString(ctx, "file")).normalize();
						if (!p.startsWith(dir)) { say("Percorso non valido"); return 0; }
						return load(p) ? 1 : 0;
					})))
				.then(ClientCommandManager.literal("origin").executes(ctx -> { setOrigin(); return 1; }))
				.then(ClientCommandManager.literal("materials").executes(ctx -> { materials(); return 1; }))
				.then(ClientCommandManager.literal("start").executes(ctx -> { start(); return 1; }))
				.then(ClientCommandManager.literal("stop").executes(ctx -> {
					BUILDER.stop(MinecraftClient.getInstance(), "interrotto dall'utente");
					return 1;
				}))
				.then(ClientCommandManager.literal("status").executes(ctx -> {
					say(BUILDER.isRunning() ? "In esecuzione, speso finora " + AuctionBuyer.fmt(BUILDER.buyer.spent) : "Fermo");
					return 1;
				}))));
	}

	public static Path schematicsDir() {
		return MinecraftClient.getInstance().runDirectory.toPath().resolve(Config.get().schematicsDir).normalize();
	}

	public static boolean load(Path p) {
		try {
			loaded = SchematicLoader.load(p);
			say("Caricata " + loaded.name() + ": " + loaded.sx() + "x" + loaded.sy() + "x" + loaded.sz()
					+ ", " + loaded.blocks().size() + " blocchi");
			return true;
		} catch (Exception e) {
			say("Errore: " + e.getMessage());
			return false;
		}
	}

	public static void materials() {
		MinecraftClient mc = MinecraftClient.getInstance();
		if (loaded == null || mc.player == null) { say("Carica prima una schematica"); return; }
		Map<Item, Integer> need = BUILDER.shortfall(mc, loaded, mc.player.getBlockPos());
		say("Da procurare (calcolato dalla tua posizione):");
		need.forEach((i, n) -> say(" - " + n + "x " + i.getName().getString()));
	}

	public static void start() {
		MinecraftClient mc = MinecraftClient.getInstance();
		if (loaded == null) { say("Carica prima una schematica"); return; }
		BUILDER.start(mc, loaded, customOrigin);
	}

	/** Imposta l'angolo (0,0,0) sul blocco libero davanti al blocco che stai guardando. */
	public static void setOrigin() {
		MinecraftClient mc = MinecraftClient.getInstance();
		if (mc.crosshairTarget != null && mc.crosshairTarget.getType() == HitResult.Type.BLOCK) {
			BlockHitResult h = (BlockHitResult) mc.crosshairTarget;
			customOrigin = h.getBlockPos().offset(h.getSide());
			say("Origine impostata su " + customOrigin.toShortString() + " (la schematica cresce verso +X, +Y, +Z)");
		} else {
			customOrigin = null;
			say("Nessun blocco guardato: origine = dove ti trovi quando avvii");
		}
	}

	public static void say(String s) {
		MinecraftClient mc = MinecraftClient.getInstance();
		if (mc.player != null) mc.player.sendMessage(Text.literal("[SchemBuilder] " + s), false);
	}
}

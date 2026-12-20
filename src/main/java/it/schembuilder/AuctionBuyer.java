package it.schembuilder;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.GenericContainerScreen;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compra un oggetto dall'asta scegliendo l'offerta col prezzo unitario piu' basso nella pagina visibile.
 * Il layout della GUI e' server-specifico: regola priceRegex / confirmItem in config/schembuilder.json.
 * Limiti v1: nessuna paginazione, nessun ordinamento automatico.
 */
public final class AuctionBuyer {
	private enum Phase { IDLE, OPEN_WAIT, PICK, CONFIRM_WAIT, SETTLE }

	private Phase phase = Phase.IDLE;
	private boolean active;
	private String failure;
	private Item item;
	private int need;
	private int timeout;
	private int wait;
	private int lastSyncId = -1;
	private double lastPrice;
	private int lastCount;
	public double spent;

	public boolean isActive() { return active; }
	public String failure() { return failure; }

	public void request(Item item, int count) {
		this.item = item;
		this.need = count;
		this.failure = null;
		this.active = true;
		this.phase = Phase.IDLE;
	}

	public void cancel(MinecraftClient mc) {
		active = false;
		phase = Phase.IDLE;
		if (mc.player != null && mc.currentScreen instanceof GenericContainerScreen) mc.player.closeHandledScreen();
	}

	private void fail(MinecraftClient mc, String why) {
		failure = why;
		cancel(mc);
	}

	public void tick(MinecraftClient mc) {
		if (!active || mc.player == null || mc.getNetworkHandler() == null) return;
		Config cfg = Config.get();

		if (wait > 0) { wait--; return; }

		switch (phase) {
			case IDLE -> {
				if (need <= 0) { active = false; return; }
				String q = Registries.ITEM.getId(item).getPath().replace('_', ' ');
				mc.getNetworkHandler().sendChatCommand(cfg.ahCommand + " " + q);
				phase = Phase.OPEN_WAIT;
				timeout = 100;
			}
			case OPEN_WAIT -> {
				if (mc.currentScreen instanceof GenericContainerScreen) {
					wait = cfg.guiDelay;
					phase = Phase.PICK;
				} else if (--timeout <= 0) fail(mc, "l'asta non si e' aperta");
			}
			case PICK -> {
				if (!(mc.currentScreen instanceof GenericContainerScreen gcs)) { fail(mc, "GUI chiusa"); return; }
				GenericContainerScreenHandler h = gcs.getScreenHandler();
				int slots = h.getRows() * 9;
				int best = -1;
				double bestUnit = Double.MAX_VALUE, bestTotal = 0;
				for (int i = 0; i < slots; i++) {
					ItemStack st = h.getSlot(i).getStack();
					if (st.isEmpty() || !st.isOf(item)) continue;
					double price = parsePrice(st, cfg);
					if (price < 0) continue;
					double unit = price / st.getCount();
					if (unit < bestUnit) { bestUnit = unit; best = i; bestTotal = price; }
				}
				if (best < 0) { fail(mc, "nessuna offerta trovata per " + item.getName().getString()); return; }
				if (bestUnit > cfg.maxUnitPrice) { fail(mc, "prezzo unitario troppo alto: " + fmt(bestUnit)); return; }
				if (spent + bestTotal > cfg.budget) { fail(mc, "budget esaurito"); return; }
				lastPrice = bestTotal;
				lastCount = h.getSlot(best).getStack().getCount();
				lastSyncId = h.syncId;
				mc.interactionManager.clickSlot(h.syncId, best, 0, SlotActionType.PICKUP, mc.player);
				phase = Phase.CONFIRM_WAIT;
				timeout = 60;
			}
			case CONFIRM_WAIT -> {
				if (cfg.confirmItem == null || cfg.confirmItem.isEmpty()) { complete(mc); return; }
				if (mc.currentScreen instanceof GenericContainerScreen gcs
						&& gcs.getScreenHandler().syncId != lastSyncId) {
					GenericContainerScreenHandler h = gcs.getScreenHandler();
					Item confirm = Registries.ITEM.get(Identifier.of(cfg.confirmItem));
					for (int i = 0; i < h.getRows() * 9; i++) {
						if (h.getSlot(i).getStack().isOf(confirm)) {
							mc.interactionManager.clickSlot(h.syncId, i, 0, SlotActionType.PICKUP, mc.player);
							complete(mc);
							return;
						}
					}
					fail(mc, "pulsante di conferma non trovato (controlla confirmItem)");
				} else if (--timeout <= 0) fail(mc, "schermata di conferma non comparsa");
			}
			case SETTLE -> phase = Phase.IDLE;
		}
	}

	private void complete(MinecraftClient mc) {
		spent += lastPrice;
		need -= lastCount;
		mc.player.sendMessage(Text.literal("[SchemBuilder] Comprato " + lastCount + "x " + item.getName().getString()
				+ " per " + fmt(lastPrice) + " (speso " + fmt(spent) + ")"), false);
		mc.player.closeHandledScreen();
		wait = 10;
		phase = need > 0 ? Phase.SETTLE : Phase.IDLE;
		if (need <= 0) active = false;
	}

	private static double parsePrice(ItemStack st, Config cfg) {
		LoreComponent lore = st.get(DataComponentTypes.LORE);
		if (lore == null) return -1;
		Pattern p = Pattern.compile(cfg.priceRegex);
		for (Text line : lore.lines()) {
			Matcher m = p.matcher(line.getString());
			if (m.find()) return parseNumber(m.group(1));
		}
		return -1;
	}

	static double parseNumber(String s) {
		s = s.replace(",", "").replace(" ", "").toLowerCase();
		double mult = 1;
		if (s.endsWith("k")) { mult = 1e3; s = s.substring(0, s.length() - 1); }
		else if (s.endsWith("m")) { mult = 1e6; s = s.substring(0, s.length() - 1); }
		else if (s.endsWith("b")) { mult = 1e9; s = s.substring(0, s.length() - 1); }
		try { return Double.parseDouble(s) * mult; } catch (NumberFormatException e) { return -1; }
	}

	static String fmt(double d) { return String.format("%,.0f", d); }
}

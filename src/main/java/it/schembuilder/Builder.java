package it.schembuilder;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Costruisce la schematica strato per strato: rompe i blocchi che ostacolano, compra i materiali
 * mancanti all'asta (via AuctionBuyer) e piazza i blocchi. Si ferma subito con stop().
 * Limiti v1: ignora le proprieta' dei blocchi (rotazioni, mezzi blocchi); serve restare entro il raggio d'azione.
 */
public final class Builder {
	public final AuctionBuyer buyer = new AuctionBuyer();

	private boolean running;
	private Schematic schem;
	private BlockPos origin;
	private List<Schematic.Entry> order;
	private int idx;
	private int cooldown;
	private int farWarn;
	private boolean walking;
	private int stepAside;
	private BlockPos breaking;
	private int breakTicks;
	private final Set<BlockPos> skipped = new HashSet<>();

	public boolean isRunning() { return running; }
	public Schematic schematic() { return schem; }

	public void start(MinecraftClient mc, Schematic s, BlockPos customOrigin) {
		this.schem = s;
		this.order = s.blocks();
		this.origin = customOrigin != null ? customOrigin : mc.player.getBlockPos();
		this.idx = 0;
		this.cooldown = 0;
		this.skipped.clear();
		this.breaking = null;
		this.buyer.spent = 0;
		this.running = true;
		msg(mc, "Build avviato su " + origin.toShortString() + " (" + order.size() + " blocchi). Premi il tasto stop o /schem stop per interrompere.");
	}

	public void stop(MinecraftClient mc, String reason) {
		if (!running) return;
		running = false;
		releaseKeys(mc);
		buyer.cancel(mc);
		msg(mc, "Build fermato: " + reason);
	}

	public void tick(MinecraftClient mc) {
		if (!running) return;
		if (mc.player == null || mc.world == null || mc.interactionManager == null) { running = false; return; }

		if (buyer.isActive()) { buyer.tick(mc); return; }
		if (buyer.failure() != null) { String f = buyer.failure(); stop(mc, "acquisto fallito: " + f); return; }

		while (idx < order.size() && isDone(mc, order.get(idx))) idx++;
		if (idx >= order.size()) { stop(mc, "completato"); return; }

		double reach = Config.get().reach;
		int limit = Math.min(order.size(), idx + 2048);
		boolean anyReach = false;
		for (int i = idx; i < limit; i++) {
			Schematic.Entry e = order.get(i);
			if (isDone(mc, e)) continue;
			BlockPos pos = origin.add(e.x(), e.y(), e.z());
			if (mc.player.getEyePos().distanceTo(Vec3d.ofCenter(pos)) <= reach) { anyReach = true; break; }
		}

		releaseKeys(mc);

		if (!anyReach) {
			Schematic.Entry e = order.get(idx);
			walkToward(mc, origin.add(e.x(), e.y(), e.z()));
			return;
		}

		if (stepAside > 0) {
			stepAside--;
			press(mc.options.backKey);
			return;
		}

		if (cooldown-- > 0) return;
		cooldown = Config.get().tickDelay;

		for (int i = idx; i < limit; i++) {
			Schematic.Entry e = order.get(i);
			BlockPos pos = origin.add(e.x(), e.y(), e.z());
			if (skipped.contains(pos) || isDone(mc, e)) continue;
			if (mc.player.getEyePos().distanceTo(Vec3d.ofCenter(pos)) > reach) continue;
			if (act(mc, e, pos)) return;
		}
	}

	/** Cammina verso il prossimo blocco da costruire finche' non e' a portata. */
	private void walkToward(MinecraftClient mc, BlockPos target) {
		Vec3d t = Vec3d.ofCenter(target);
		Vec3d p = mc.player.getPos();
		double dx = t.x - p.x, dz = t.z - p.z;
		if (Math.sqrt(dx * dx + dz * dz) < 1.5) {
			if (farWarn-- <= 0) {
				farWarn = 100;
				msg(mc, "Il prossimo blocco e' troppo in alto/basso per raggiungerlo da qui: sistemati in verticale (scala, pilastro) e riprende da solo.");
			}
			return;
		}
		float yaw = (float) (MathHelper.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
		mc.player.setYaw(yaw);
		press(mc.options.forwardKey);
		if (mc.player.horizontalCollision && mc.player.isOnGround()) press(mc.options.jumpKey);
	}

	private void press(KeyBinding k) {
		k.setPressed(true);
		walking = true;
	}

	private void releaseKeys(MinecraftClient mc) {
		if (!walking) return;
		mc.options.forwardKey.setPressed(false);
		mc.options.backKey.setPressed(false);
		mc.options.jumpKey.setPressed(false);
		walking = false;
	}

	private boolean isDone(MinecraftClient mc, Schematic.Entry e) {
		BlockPos pos = origin.add(e.x(), e.y(), e.z());
		return skipped.contains(pos) || mc.world.getBlockState(pos).isOf(e.block());
	}

	/** @return true se ha fatto (o sta aspettando) qualcosa in questo tick. */
	private boolean act(MinecraftClient mc, Schematic.Entry e, BlockPos pos) {
		BlockState bs = mc.world.getBlockState(pos);

		// 1) fare posto: rompere cio' che c'e' al posto del blocco
		if (!bs.isAir() && !bs.isReplaceable()) {
			if (bs.getHardness(mc.world, pos) < 0) { skipped.add(pos); return false; }
			if (!pos.equals(breaking)) { breaking = pos; breakTicks = 0; }
			if (++breakTicks > 200) { skipped.add(pos); breaking = null; return false; }
			mc.interactionManager.updateBlockBreakingProgress(pos, Direction.UP);
			mc.player.swingHand(Hand.MAIN_HAND);
			cooldown = 0;
			return true;
		}
		breaking = null;

		// 2) servono materiali?
		Item item = e.block().asItem();
		int slot = findSlot(mc.player.getInventory(), item);
		if (slot < 0) {
			int missing = remaining(mc, item) - count(mc.player.getInventory(), item);
			int n = Math.max(1, Math.min(missing, Config.get().buyBatch));
			msg(mc, "Mancano " + n + "x " + item.getName().getString() + ": cerco all'asta...");
			buyer.request(item, n);
			return true;
		}

		// 3) mettere l'oggetto in mano
		PlayerInventory inv = mc.player.getInventory();
		if (slot >= 9) {
			mc.interactionManager.clickSlot(mc.player.playerScreenHandler.syncId, slot, inv.getSelectedSlot(), SlotActionType.SWAP, mc.player);
			return true;
		}
		inv.setSelectedSlot(slot);

		if (mc.player.getBoundingBox().intersects(new Box(pos))) { stepAside = 10; return true; }

		// 4) piazzare contro un blocco vicino
		for (Direction d : Direction.values()) {
			BlockPos np = pos.offset(d);
			BlockState ns = mc.world.getBlockState(np);
			if (ns.isAir() || ns.isReplaceable() || !ns.getFluidState().isEmpty()) continue;
			Direction face = d.getOpposite();
			Vec3d hitPos = Vec3d.ofCenter(np).add(face.getOffsetX() * 0.5, face.getOffsetY() * 0.5, face.getOffsetZ() * 0.5);
			mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, new BlockHitResult(hitPos, face, np, false));
			mc.player.swingHand(Hand.MAIN_HAND);
			return true;
		}
		return false; // nessun appoggio: riprova quando i vicini sono stati piazzati
	}

	private int remaining(MinecraftClient mc, Item item) {
		int n = 0;
		for (int i = idx; i < order.size(); i++) {
			Schematic.Entry e = order.get(i);
			if (e.block().asItem() != item) continue;
			if (!isDone(mc, e)) n++;
		}
		return n;
	}

	private static int findSlot(PlayerInventory inv, Item item) {
		// preferisce la hotbar
		for (int i = 0; i < 36; i++) {
			ItemStack s = inv.getStack(i);
			if (!s.isEmpty() && s.isOf(item)) return i;
		}
		return -1;
	}

	private static int count(PlayerInventory inv, Item item) {
		int c = 0;
		for (int i = 0; i < inv.size(); i++) {
			ItemStack s = inv.getStack(i);
			if (s.isOf(item)) c += s.getCount();
		}
		return c;
	}

	/** Materiali ancora da piazzare meno quelli gia' nell'inventario. */
	public Map<Item, Integer> shortfall(MinecraftClient mc, Schematic s, BlockPos org) {
		Map<Item, Integer> need = new HashMap<>();
		for (Schematic.Entry e : s.blocks()) {
			Item it = e.block().asItem();
			if (it == net.minecraft.item.Items.AIR) continue;
			if (mc.world != null && mc.world.getBlockState(org.add(e.x(), e.y(), e.z())).isOf(e.block())) continue;
			need.merge(it, 1, Integer::sum);
		}
		need.replaceAll((k, v) -> Math.max(0, v - count(mc.player.getInventory(), k)));
		need.values().removeIf(v -> v == 0);
		return need;
	}

	private static void msg(MinecraftClient mc, String s) {
		if (mc.player != null) mc.player.sendMessage(Text.literal("[SchemBuilder] " + s), false);
	}
}

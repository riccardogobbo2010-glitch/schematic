package it.schembuilder;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.client.gui.screen.ingame.GenericContainerScreen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Costruttore autonomo: cammina, rompe gli ostacoli, sale con pilastri, compra i materiali all'asta,
 * mangia, butta i rifiuti di scavo e piazza i blocchi. Si ferma da solo se la vita e' bassa, se resta
 * bloccato per troppo tempo o a fine lavoro. Si interrompe subito con stop().
 * Limiti: ignora le proprieta' dei blocchi (rotazioni, mezzi blocchi); nessun pathfinding avanzato.
 */
public final class Builder {
	public final AuctionBuyer buyer = new AuctionBuyer();

	/** Blocchi usati come scaffolding per salire. */
	private static final Set<Item> SCAFFOLD = Set.of(Items.COBBLESTONE, Items.DIRT, Items.NETHERRACK, Items.STONE, Items.COBBLED_DEEPSLATE);
	/** Unici oggetti che il bot butta via: i rifiuti tipici dello scavo. Mai nient'altro. */
	private static final Set<Item> JUNK = Set.of(Items.DIRT, Items.COARSE_DIRT, Items.ROOTED_DIRT, Items.COBBLESTONE, Items.STONE,
			Items.DEEPSLATE, Items.COBBLED_DEEPSLATE, Items.GRAVEL, Items.SAND, Items.ANDESITE, Items.DIORITE, Items.GRANITE,
			Items.TUFF, Items.NETHERRACK, Items.FLINT, Items.WHEAT_SEEDS, Items.STICK);

	private boolean running;
	private Schematic schem;
	private BlockPos origin;
	private List<Schematic.Entry> order;
	private final Long2ObjectOpenHashMap<Block> want = new Long2ObjectOpenHashMap<>();
	private Set<Item> materials = new HashSet<>();
	private final Set<BlockPos> scaffold = new HashSet<>();
	private final Set<BlockPos> skipped = new HashSet<>();

	private int idx;
	private int cooldown;
	private int farWarn;
	private int now;
	private int lastActivity;
	private Vec3d lastPos = Vec3d.ZERO;
	private boolean walking;
	private int stepAside;
	private int stuck;
	private int strafe;
	private int strafeDir = 1;
	private BlockPos breaking;
	private int breakTicks;
	private String action = "avvio";

	public boolean isRunning() { return running; }
	public Schematic schematic() { return schem; }

	public void start(MinecraftClient mc, Schematic s, BlockPos customOrigin) {
		this.schem = s;
		this.origin = customOrigin != null ? customOrigin : mc.player.getBlockPos();
		List<Schematic.Entry> clear = new ArrayList<>(), build = new ArrayList<>();
		for (Schematic.Entry e : s.blocks()) {
			if (e.block() == Blocks.AIR) {
				if (!Config.get().clearAir) continue;
				// tiene solo le celle da liberare: non vuote ora, oppure in chunk non ancora caricati
				BlockPos p = origin.add(e.x(), e.y(), e.z());
				if (mc.world.getChunkManager().isChunkLoaded(p.getX() >> 4, p.getZ() >> 4)) {
					BlockState st = mc.world.getBlockState(p);
					if (st.isAir() || st.isReplaceable()) continue;
				}
				clear.add(e);
			} else build.add(e);
		}
		// scavo: dall'alto verso il basso; costruzione: dal basso verso l'alto. In ogni strato percorso a serpentina.
		clear.sort(Comparator.<Schematic.Entry>comparingInt(Schematic.Entry::y).reversed().thenComparingInt(Schematic.Entry::z)
				.thenComparingInt(e -> (e.z() & 1) == 0 ? e.x() : -e.x()));
		build.sort(Comparator.<Schematic.Entry>comparingInt(Schematic.Entry::y).thenComparingInt(Schematic.Entry::z)
				.thenComparingInt(e -> (e.z() & 1) == 0 ? e.x() : -e.x()));
		List<Schematic.Entry> all = new ArrayList<>(clear.size() + build.size());
		all.addAll(clear);
		all.addAll(build);
		this.order = all;
		this.idx = 0;
		this.cooldown = 0;
		this.now = 0;
		this.lastActivity = 0;
		this.lastPos = mc.player.getEntityPos();
		this.skipped.clear();
		this.scaffold.clear();
		this.want.clear();
		for (Schematic.Entry e : order) want.put(origin.add(e.x(), e.y(), e.z()).asLong(), e.block());
		this.materials = new HashSet<>(s.materials().keySet());
		this.breaking = null;
		this.buyer.spent = 0;
		this.running = true;
		mc.options.pauseOnLostFocus = false; // non mettere in pausa se esci dalla finestra
		msg(mc, "Build avviato su " + origin.toShortString() + " (" + build.size() + " blocchi, " + clear.size() + " celle da liberare). Tasto K o /schem stop per fermare.");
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
		ClientPlayerEntity pl = mc.player;
		if (pl == null || mc.world == null || mc.interactionManager == null) { running = false; return; }
		now++;

		if (pl.getHealth() <= 0) { stop(mc, "sei morto"); return; }
		if (pl.getHealth() < Config.get().minHealth) { stop(mc, "vita bassa (" + (int) pl.getHealth() + ")"); return; }

		if (buyer.isActive()) { buyer.tick(mc); lastActivity = now; return; }
		if (buyer.failure() != null) { stop(mc, "acquisto fallito: " + buyer.failure()); return; }

		// schermate: chiudi menu pausa e contenitori rimasti aperti, aspetta se c'e' la chat
		if (mc.currentScreen instanceof GameMenuScreen) mc.setScreen(null);
		else if (mc.currentScreen instanceof GenericContainerScreen) pl.closeHandledScreen();
		else if (mc.currentScreen != null) { releaseKeys(mc); return; }

		releaseKeys(mc);

		// watchdog: se non c'e' attivita' per 60 secondi, ferma
		if (now % 20 == 0) {
			Vec3d p = pl.getEntityPos();
			if (p.distanceTo(lastPos) > 0.3) lastActivity = now;
			lastPos = p;
		}
		if (now - lastActivity > 1200) { stop(mc, "bloccato da 60 secondi (nessun progresso)"); return; }

		if (eat(mc)) { lastActivity = now; return; }
		if (dropJunk(mc)) { lastActivity = now; return; }

		int adv = 0;
		while (idx < order.size() && adv < 4000 && isDone(mc, order.get(idx))) { idx++; adv++; }
		if (adv >= 4000) return; // continua al prossimo tick, senza bloccare il gioco

		if (idx >= order.size()) {
			if (cleanup(mc)) { lastActivity = now; return; }
			pl.playSound(SoundEvents.ENTITY_PLAYER_LEVELUP, 1.0f, 1.0f);
			stop(mc, "COMPLETATO");
			return;
		}

		if (now % 100 == 0) msg(mc, status());

		double reach = Config.get().reach;
		double r2 = reach * reach;
		Vec3d eye = pl.getEyePos();
		int limit = Math.min(order.size(), idx + 512);
		boolean anyReach = false;
		for (int i = idx; i < limit; i++) {
			Schematic.Entry e = order.get(i);
			if (!within(eye, e, r2)) continue;
			if (isDone(mc, e)) continue;
			anyReach = true;
			break;
		}

		if (!anyReach) {
			Schematic.Entry e = order.get(idx);
			approach(mc, origin.add(e.x(), e.y(), e.z()));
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
			if (!within(eye, e, r2)) continue;
			BlockPos pos = origin.add(e.x(), e.y(), e.z());
			if (skipped.contains(pos) || isDone(mc, e)) continue;
			if (act(mc, e, pos)) { lastActivity = now; return; }
		}
	}

	public String status() {
		return "stato: " + action + " | " + Math.min(idx, order.size()) + "/" + order.size() + " celle";
	}

	private boolean within(Vec3d eye, Schematic.Entry e, double r2) {
		double dx = origin.getX() + e.x() + 0.5 - eye.x;
		double dy = origin.getY() + e.y() + 0.5 - eye.y;
		double dz = origin.getZ() + e.z() + 0.5 - eye.z;
		return dx * dx + dy * dy + dz * dz <= r2;
	}

	// ------------------------------------------------------------------ azioni

	private boolean isDone(MinecraftClient mc, Schematic.Entry e) {
		BlockPos pos = origin.add(e.x(), e.y(), e.z());
		if (skipped.contains(pos)) return true;
		BlockState bs = mc.world.getBlockState(pos);
		if (e.block() == Blocks.AIR) return bs.isAir() || bs.isReplaceable();
		return bs.isOf(e.block());
	}

	/** @return true se ha fatto (o sta aspettando) qualcosa in questo tick. */
	private boolean act(MinecraftClient mc, Schematic.Entry e, BlockPos pos) {
		BlockState bs = mc.world.getBlockState(pos);

		// 1) fare posto: rompere cio' che c'e' al posto del blocco
		if (!bs.isAir() && !bs.isReplaceable()) {
			if (bs.getHardness(mc.world, pos) < 0) { skipped.add(pos); return false; }
			if (bs.hasBlockEntity()) { // casse, spawner, ecc.: mai rompere
				skipped.add(pos);
				msg(mc, "Ignoro un blocco speciale a " + pos.toShortString() + " (cassa/spawner...)");
				return false;
			}
			if (!pos.equals(breaking)) { breaking = pos; breakTicks = 0; }
			if (++breakTicks > 300) { skipped.add(pos); breaking = null; return false; }
			breakBlock(mc, pos);
			cooldown = 0;
			return true;
		}
		breaking = null;
		if (e.block() == Blocks.AIR) return false;

		// 2) servono materiali?
		Item item = e.block().asItem();
		int slot = findSlot(mc.player.getInventory(), item);
		if (slot < 0) {
			int missing = remaining(mc, item) - count(mc.player.getInventory(), item);
			int n = Math.max(1, Math.min(missing, Config.get().buyBatch));
			action = "compro " + item.getName().getString();
			msg(mc, "Mancano " + n + "x " + item.getName().getString() + ": cerco all'asta...");
			buyer.request(item, n);
			return true;
		}

		// 3) mettere l'oggetto in mano
		if (!selectSlotIndex(mc, slot, 1)) return true;

		// 4) non piazzare dentro se stessi
		if (mc.player.getBoundingBox().intersects(new Box(pos))) { stepAside = 10; return true; }

		// 5) piazzare contro un blocco vicino
		for (Direction d : Direction.values()) {
			BlockPos np = pos.offset(d);
			BlockState ns = mc.world.getBlockState(np);
			if (ns.isAir() || ns.isReplaceable() || !ns.getFluidState().isEmpty()) continue;
			Direction face = d.getOpposite();
			Vec3d hitPos = Vec3d.ofCenter(np).add(face.getOffsetX() * 0.5, face.getOffsetY() * 0.5, face.getOffsetZ() * 0.5);
			action = "piazzo " + e.block().getName().getString() + " a " + pos.toShortString();
			mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, new BlockHitResult(hitPos, face, np, false));
			mc.player.swingHand(Hand.MAIN_HAND);
			return true;
		}
		return false; // nessun appoggio: riprova quando i vicini sono stati piazzati
	}

	private void breakBlock(MinecraftClient mc, BlockPos pos) {
		BlockState bs = mc.world.getBlockState(pos);
		int best = -1;
		float bestSpeed = 1.0f;
		PlayerInventory inv = mc.player.getInventory();
		for (int i = 0; i < 36; i++) {
			ItemStack st = inv.getStack(i);
			if (st.isEmpty()) continue;
			float sp = st.getMiningSpeedMultiplier(bs);
			if (sp > bestSpeed) { bestSpeed = sp; best = i; }
		}
		if (best >= 0 && !selectSlotIndex(mc, best, 0)) return;
		action = "rompo " + pos.toShortString();
		mc.interactionManager.updateBlockBreakingProgress(pos, Direction.UP);
		mc.player.swingHand(Hand.MAIN_HAND);
	}

	// ------------------------------------------------------------------ movimento

	private void approach(MinecraftClient mc, BlockPos target) {
		ClientPlayerEntity pl = mc.player;
		Vec3d t = Vec3d.ofCenter(target);
		double dx = t.x - pl.getX(), dz = t.z - pl.getZ();
		double hd = Math.sqrt(dx * dx + dz * dz);
		double vy = t.y - pl.getEyeY();

		if (vy > 0) {
			if (hd > 2.5) { walkToward(mc, t); return; }
			pillar(mc);
			lastActivity = now;
			return;
		}
		// bersaglio allo stesso livello o piu' in basso
		if (hd > 2.5 || Math.abs(vy) <= 3.0 || hd > 0.8) { walkToward(mc, t); return; }

		// sopra il punto da scavare: scava sotto i piedi (mai blocchi veri della schematica)
		BlockPos below = pl.getBlockPos().down();
		BlockState bs = mc.world.getBlockState(below);
		Block w = want.get(below.asLong());
		boolean protectedBlock = w != null && w != Blocks.AIR;
		if (!bs.isAir() && !protectedBlock && !bs.hasBlockEntity() && bs.getHardness(mc.world, below) >= 0) {
			breakBlock(mc, below);
			lastActivity = now;
			return;
		}
		if (farWarn-- <= 0) {
			farWarn = 100;
			msg(mc, "Non riesco a raggiungere il prossimo blocco da qui.");
		}
	}

	private void walkToward(MinecraftClient mc, Vec3d t) {
		ClientPlayerEntity pl = mc.player;
		double dx = t.x - pl.getX(), dz = t.z - pl.getZ();
		float yaw = (float) (MathHelper.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
		pl.setYaw(yaw);
		action = "cammino verso " + BlockPos.ofFloored(t).toShortString();
		press(mc.options.forwardKey);

		if (strafe > 0) {
			strafe--;
			press(strafeDir > 0 ? mc.options.leftKey : mc.options.rightKey);
		}

		if (!pl.horizontalCollision) { stuck = 0; return; }
		stuck++;
		if (stuck <= 8) {
			if (pl.isOnGround()) press(mc.options.jumpKey);
			return;
		}
		// bloccato da un muro: rompi quello che non fa parte della schematica, altrimenti aggira
		Direction dir = Direction.fromHorizontalDegrees(yaw);
		BlockPos f = pl.getBlockPos().offset(dir);
		boolean protectedBlock = false;
		for (int dy = 0; dy < 2; dy++) {
			BlockPos b = f.up(dy);
			BlockState bs = mc.world.getBlockState(b);
			if (bs.isAir() || bs.isReplaceable() || bs.getHardness(mc.world, b) < 0) continue;
			Block w = want.get(b.asLong());
			if (w != null && w != Blocks.AIR && bs.isOf(w)) { protectedBlock = true; continue; }
			if (bs.hasBlockEntity()) { protectedBlock = true; continue; }
			breakBlock(mc, b);
			lastActivity = now;
			return;
		}
		if (protectedBlock && strafe == 0) {
			strafe = 25;
			strafeDir = -strafeDir;
		} else if (pl.isOnGround()) {
			press(mc.options.jumpKey);
		}
	}

	/** Sale di un blocco alla volta piazzando scaffolding sotto i piedi. */
	private void pillar(MinecraftClient mc) {
		ClientPlayerEntity pl = mc.player;
		action = "salgo con un pilastro";
		int si = findScaffold(pl.getInventory(), true);
		if (si < 0) si = findScaffold(pl.getInventory(), false);
		if (si < 0) {
			msg(mc, "Mi serve un blocco per salire: compro cobblestone...");
			buyer.request(Items.COBBLESTONE, 64);
			return;
		}
		if (!selectSlotIndex(mc, si, 2)) return;
		pl.setPitch(90.0f);
		if (pl.isOnGround()) { press(mc.options.jumpKey); return; }

		BlockPos place = pl.getBlockPos().down();
		BlockPos base = place.down();
		if (!mc.world.getBlockState(place).isAir() || mc.world.getBlockState(base).isAir()) return;
		if (pl.getBoundingBox().intersects(new Box(place))) return;
		Vec3d hit = Vec3d.ofCenter(base).add(0, 0.5, 0);
		mc.interactionManager.interactBlock(pl, Hand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, base, false));
		pl.swingHand(Hand.MAIN_HAND);
		scaffold.add(place);
	}

	/** A fine lavoro: se sei sopra un pilastro, lo smonti scendendo. */
	private boolean cleanup(MinecraftClient mc) {
		scaffold.removeIf(p -> mc.world.getBlockState(p).isAir());
		if (scaffold.isEmpty()) return false;
		BlockPos below = mc.player.getBlockPos().down();
		if (scaffold.contains(below)) {
			mc.player.setPitch(90.0f);
			breakBlock(mc, below);
			return true;
		}
		scaffold.clear();
		return false;
	}

	private void press(KeyBinding k) {
		k.setPressed(true);
		walking = true;
	}

	private void releaseKeys(MinecraftClient mc) {
		if (!walking) return;
		mc.options.forwardKey.setPressed(false);
		mc.options.backKey.setPressed(false);
		mc.options.leftKey.setPressed(false);
		mc.options.rightKey.setPressed(false);
		mc.options.jumpKey.setPressed(false);
		mc.options.useKey.setPressed(false);
		walking = false;
	}

	// ------------------------------------------------------------------ cibo e rifiuti

	private boolean eat(MinecraftClient mc) {
		ClientPlayerEntity pl = mc.player;
		if (pl.getHungerManager().getFoodLevel() > Config.get().eatBelow && !pl.isUsingItem()) return false;
		PlayerInventory inv = pl.getInventory();
		for (int i = 0; i < 36; i++) {
			ItemStack st = inv.getStack(i);
			if (!st.isEmpty() && st.contains(DataComponentTypes.FOOD)) {
				if (!selectSlotIndex(mc, i, 3)) return true;
				press(mc.options.useKey);
				return true;
			}
		}
		return false;
	}

	/** Se l'inventario e' quasi pieno butta via (solo) i rifiuti di scavo, guardando lontano dalla costruzione. */
	private boolean dropJunk(MinecraftClient mc) {
		ClientPlayerEntity pl = mc.player;
		PlayerInventory inv = pl.getInventory();
		int free = 0;
		for (int i = 0; i < 36; i++) if (inv.getStack(i).isEmpty()) free++;
		if (free > Config.get().minFreeSlots) return false;

		int scaffoldKept = 0;
		for (int i = 0; i < 36; i++) {
			ItemStack st = inv.getStack(i);
			if (st.isEmpty()) continue;
			Item it = st.getItem();
			if (!JUNK.contains(it) || materials.contains(it)) continue;
			if (st.contains(DataComponentTypes.CUSTOM_NAME) || st.contains(DataComponentTypes.ENCHANTMENTS)) continue;
			if (SCAFFOLD.contains(it) && scaffoldKept < 64) { scaffoldKept += st.getCount(); continue; }

			// guarda lontano dal centro della schematica, cosi' gli oggetti non vengono raccolti di nuovo
			double cx = origin.getX() + schem.sx() / 2.0, cz = origin.getZ() + schem.sz() / 2.0;
			double dx = pl.getX() - cx, dz = pl.getZ() - cz;
			pl.setYaw((float) (MathHelper.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f);
			pl.setPitch(0.0f);
			int handlerSlot = i < 9 ? 36 + i : i;
			mc.interactionManager.clickSlot(pl.playerScreenHandler.syncId, handlerSlot, 1, SlotActionType.THROW, pl);
			return true;
		}
		return false;
	}

	// ------------------------------------------------------------------ inventario

	/** Seleziona lo slot (0-35). Se e' nello zaino lo scambia in mano e ritorna false (riprova al prossimo tick). */
	private boolean selectSlotIndex(MinecraftClient mc, int invIndex, int hotbarTarget) {
		PlayerInventory inv = mc.player.getInventory();
		if (invIndex < 9) {
			inv.setSelectedSlot(invIndex);
			return true;
		}
		// slot fissi in hotbar (0 attrezzo, 1 blocchi, 2 scaffolding, 3 cibo): niente va e vieni di scambi
		inv.setSelectedSlot(hotbarTarget);
		mc.interactionManager.clickSlot(mc.player.playerScreenHandler.syncId, invIndex, hotbarTarget, SlotActionType.SWAP, mc.player);
		return false;
	}

	private int findScaffold(PlayerInventory inv, boolean excludeMaterials) {
		for (int i = 0; i < 36; i++) {
			ItemStack s = inv.getStack(i);
			if (s.isEmpty() || !SCAFFOLD.contains(s.getItem())) continue;
			if (excludeMaterials && materials.contains(s.getItem())) continue;
			return i;
		}
		return -1;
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
			if (it == Items.AIR) continue;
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

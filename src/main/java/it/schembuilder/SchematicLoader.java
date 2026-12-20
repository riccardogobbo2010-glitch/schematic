package it.schembuilder;

import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtSizeTracker;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Legge .litematic e .schem (Sponge v2/v3). Importa solo il tipo di blocco, non le proprieta' (rotazioni ecc.). */
public final class SchematicLoader {
	private SchematicLoader() {}

	public static Schematic load(Path p) throws IOException {
		String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
		NbtCompound root;
		try (InputStream in = Files.newInputStream(p)) {
			root = NbtIo.readCompressed(in, NbtSizeTracker.ofUnlimitedBytes());
		}
		List<Schematic.Entry> out = new ArrayList<>();
		if (n.endsWith(".litematic")) readLitematic(root, out);
		else if (n.endsWith(".schem")) readSponge(root, out);
		else throw new IOException("Formato non supportato: usa .litematic o .schem");
		if (out.isEmpty()) throw new IOException("Schematica vuota");

		int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (Schematic.Entry e : out) {
			minX = Math.min(minX, e.x()); maxX = Math.max(maxX, e.x());
			minY = Math.min(minY, e.y()); maxY = Math.max(maxY, e.y());
			minZ = Math.min(minZ, e.z()); maxZ = Math.max(maxZ, e.z());
		}
		List<Schematic.Entry> norm = new ArrayList<>(out.size());
		for (Schematic.Entry e : out) norm.add(new Schematic.Entry(e.x() - minX, e.y() - minY, e.z() - minZ, e.block()));
		norm.sort(Comparator.comparingInt(Schematic.Entry::y).thenComparingInt(Schematic.Entry::z).thenComparingInt(Schematic.Entry::x));
		String name = p.getFileName().toString();
		return new Schematic(name, maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1, norm);
	}

	static Block block(String state) {
		try {
			int b = state.indexOf('[');
			String id = b < 0 ? state : state.substring(0, b);
			return Registries.BLOCK.get(Identifier.of(id));
		} catch (Exception e) {
			return Blocks.AIR;
		}
	}

	private static void readLitematic(NbtCompound root, List<Schematic.Entry> out) {
		NbtCompound regions = root.getCompoundOrEmpty("Regions");
		for (String key : regions.getKeys()) {
			NbtCompound r = regions.getCompoundOrEmpty(key);
			NbtCompound pos = r.getCompoundOrEmpty("Position");
			NbtCompound size = r.getCompoundOrEmpty("Size");
			int sx = size.getInt("x", 0), sy = size.getInt("y", 0), sz = size.getInt("z", 0);
			int ox = pos.getInt("x", 0) + (sx < 0 ? sx + 1 : 0);
			int oy = pos.getInt("y", 0) + (sy < 0 ? sy + 1 : 0);
			int oz = pos.getInt("z", 0) + (sz < 0 ? sz + 1 : 0);
			int ax = Math.abs(sx), ay = Math.abs(sy), az = Math.abs(sz);

			NbtList pal = r.getListOrEmpty("BlockStatePalette");
			Block[] blocks = new Block[pal.size()];
			for (int i = 0; i < blocks.length; i++) blocks[i] = block(pal.getCompoundOrEmpty(i).getString("Name", ""));

			long[] data = r.getLongArray("BlockStates").orElse(new long[0]);
			int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, pal.size() - 1)));
			long mask = (1L << bits) - 1;

			for (int y = 0; y < ay; y++)
				for (int z = 0; z < az; z++)
					for (int x = 0; x < ax; x++) {
						long index = ((long) y * az + z) * ax + x;
						long startBit = index * bits;
						int startLong = (int) (startBit >>> 6);
						int endLong = (int) (((index + 1) * bits - 1) >>> 6);
						int offset = (int) (startBit & 63);
						if (endLong >= data.length) continue;
						long v;
						if (startLong == endLong) v = (data[startLong] >>> offset) & mask;
						else v = ((data[startLong] >>> offset) | (data[endLong] << (64 - offset))) & mask;
						if (v >= blocks.length) continue;
						Block b = blocks[(int) v];
						if (b == Blocks.AIR || b == Blocks.CAVE_AIR || b == Blocks.VOID_AIR) continue;
						out.add(new Schematic.Entry(ox + x, oy + y, oz + z, b));
					}
		}
	}

	private static void readSponge(NbtCompound root, List<Schematic.Entry> out) {
		NbtCompound s = root.contains("Schematic") ? root.getCompoundOrEmpty("Schematic") : root;
		int w = s.getShort("Width", (short) 0) & 0xFFFF;
		int l = s.getShort("Length", (short) 0) & 0xFFFF;
		if (w == 0 || l == 0) return;
		NbtCompound holder = s.contains("Blocks") ? s.getCompoundOrEmpty("Blocks") : s;
		NbtCompound palTag = holder.getCompoundOrEmpty("Palette");
		byte[] data = (holder.contains("Data") ? holder.getByteArray("Data") : holder.getByteArray("BlockData")).orElse(new byte[0]);

		Map<Integer, Block> pal = new HashMap<>();
		for (String key : palTag.getKeys()) pal.put(palTag.getInt(key, 0), block(key));

		int i = 0, idx = 0;
		while (i < data.length) {
			int v = 0, shift = 0;
			while (true) {
				byte b = data[i++];
				v |= (b & 0x7F) << shift;
				if ((b & 0x80) == 0) break;
				shift += 7;
			}
			Block b = pal.getOrDefault(v, Blocks.AIR);
			if (b != Blocks.AIR && b != Blocks.CAVE_AIR && b != Blocks.VOID_AIR) {
				int x = idx % w;
				int z = (idx / w) % l;
				int y = idx / (w * l);
				out.add(new Schematic.Entry(x, y, z, b));
			}
			idx++;
		}
	}
}

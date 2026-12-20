package it.schembuilder;

import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.item.Items;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Schematica normalizzata: coordinate relative con origine (0,0,0), ordinate per strato. */
public record Schematic(String name, int sx, int sy, int sz, List<Entry> blocks) {

	public record Entry(int x, int y, int z, Block block) {}

	/** Numero di blocchi veri (aria esclusa). */
	public int solidCount() {
		int n = 0;
		for (Entry e : blocks) if (e.block() != net.minecraft.block.Blocks.AIR) n++;
		return n;
	}

	public Map<Item, Integer> materials() {
		Map<Item, Integer> m = new LinkedHashMap<>();
		for (Entry e : blocks) {
			Item i = e.block().asItem();
			if (i == Items.AIR) continue;
			m.merge(i, 1, Integer::sum);
		}
		return m;
	}
}

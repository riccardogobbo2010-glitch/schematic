package it.schembuilder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

/** Configurazione in config/schembuilder.json. Tutto cio' che dipende dal server sta qui. */
public final class Config {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static Config INSTANCE;

	/** Tick di attesa tra un'azione e l'altra (20 tick = 1 s). */
	public int tickDelay = 3;
	/** Si ferma se la vita scende sotto questo valore (20 = 10 cuori). */
	public float minHealth = 8;
	/** Mangia quando la fame scende a questo livello o meno (max 20). */
	public int eatBelow = 14;
	/** Butta i rifiuti di scavo quando restano al massimo tanti slot liberi. */
	public int minFreeSlots = 3;
	/** Se true scava/pulisce anche le celle vuote (aria) della schematica, es. interni e scantinati. */
	public boolean clearAir = true;
	/** Distanza massima per rompere/piazzare. */
	public double reach = 4.5;
	/** Cartella schematiche (relativa alla cartella di gioco). */
	public String schematicsDir = "schematics";

	/** Comando che apre l'asta; viene aggiunto il nome dell'oggetto. */
	public String ahCommand = "ah";
	/** Regex per leggere il prezzo dal lore dell'oggetto in asta. Gruppo 1 = numero con suffisso K/M/B opzionale. */
	public String priceRegex = "(?i)price:?\\s*\\$?([\\d.,]+\\s*[kmb]?)";
	/** Oggetto da cliccare nella schermata di conferma ("" se non c'e' conferma). */
	public String confirmItem = "minecraft:lime_stained_glass_pane";
	/** Attesa (tick) dopo l'apertura di una GUI prima di leggerla. */
	public int guiDelay = 6;
	/** Massimo numero di oggetti da comprare per ogni richiesta. */
	public int buyBatch = 256;
	/** Prezzo massimo per singolo oggetto (sicurezza). */
	public double maxUnitPrice = 100_000;
	/** Budget totale massimo per sessione di build. */
	public double budget = 1_000_000;

	public static Config get() {
		if (INSTANCE == null) load();
		return INSTANCE;
	}

	public static void load() {
		Path p = FabricLoader.getInstance().getConfigDir().resolve("schembuilder.json");
		try {
			if (Files.exists(p)) {
				INSTANCE = GSON.fromJson(Files.readString(p), Config.class);
			} else {
				INSTANCE = new Config();
				Files.writeString(p, GSON.toJson(INSTANCE));
			}
		} catch (Exception e) {
			INSTANCE = new Config();
		}
	}
}

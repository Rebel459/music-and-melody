package net.rebel459.music_and_melody.client;

import net.minecraft.util.StringRepresentable;
import net.rebel459.music_and_melody.client.util.AtomicFiles;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.datafixers.util.Either;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import me.shedaniel.autoconfig.AutoConfig;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.Identifier;
import net.rebel459.music_and_melody.MusicAndMelody;
import net.rebel459.music_and_melody.client.util.SafeIdentifier;
import net.rebel459.music_and_melody.config.MaMDataConfig;
import net.rebel459.unified.api.core.UnifiedPlatform;
import org.jspecify.annotations.NonNull;
import net.rebel459.music_and_melody.client.util.EventHelper;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public class Event {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public static final Identifier DEFAULT_ICON = Identifier.withDefaultNamespace("textures/misc/unknown_pack.png");
    public static final Path CONFIG_DIR = Path.of("config", MusicAndMelody.MOD_ID, "events");

    private static final List<Source> RESOURCE_SOURCES = new ArrayList<>();
    private static final List<Source> CONFIG_SOURCES = new ArrayList<>();
    private static final List<Source> SOURCES = new ArrayList<>();

    public static Set<Event> VERY_HIGH_PRIORITY = new HashSet<>();
    public static Set<Event> HIGH_PRIORITY = new HashSet<>();
    public static Set<Event> MEDIUM_PRIORITY = new HashSet<>();
    public static Set<Event> LOW_PRIORITY = new HashSet<>();
    public static Set<Event> VERY_LOW_PRIORITY = new HashSet<>();

    public final Identifier source;
    public CategoryType category;
    public SafeIdentifier music;
    public List<Condition> conditions;
    public PriorityType priority;
    public boolean replace;
    public boolean sustain;
    public boolean constant;
    public int weight;

    public Event(Identifier source, CategoryType category, SafeIdentifier music, List<Condition> conditions, PriorityType priority, boolean replace, boolean sustain, boolean constant, int weight) {
        this.source = source;
        this.category = category;
        this.music = music;
        this.conditions = conditions;
        this.priority = priority;
        this.replace = replace;
        this.sustain = sustain;
        this.constant = constant;
        this.weight = weight;

        switch (priority) {
            case PriorityType.VERY_HIGH -> VERY_HIGH_PRIORITY.add(this);
            case PriorityType.HIGH -> HIGH_PRIORITY.add(this);
            case PriorityType.MEDIUM -> MEDIUM_PRIORITY.add(this);
            case PriorityType.LOW -> LOW_PRIORITY.add(this);
            case PriorityType.VERY_LOW -> VERY_LOW_PRIORITY.add(this);
        }
    }

    public static synchronized void reloadResourceEvents(Map<Identifier, Record> records) {
        RESOURCE_SOURCES.clear();
        records.entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().toString(), String.CASE_INSENSITIVE_ORDER))
                .map(entry -> new Source(entry.getKey(), entry.getValue(), null))
                .forEach(record -> {
                    boolean shouldLoad = true;
                    for (String mod : record.record.dependencies()) {
                        if (!UnifiedPlatform.isModLoaded(mod)) {
                            shouldLoad = false;
                            break;
                        }
                    }
                    if (shouldLoad) RESOURCE_SOURCES.add(record);
                });
        reloadConfigEvents();
    }

    public static synchronized void reloadConfigEvents() {
        CONFIG_SOURCES.clear();

        try {
            Files.createDirectories(CONFIG_DIR);
        } catch (IOException exception) {
            LogUtils.getLogger().warn("Failed to create event music config directory: " + CONFIG_DIR, exception);
            rebuildEvents();
            return;
        }

        Set<String> usedPaths = new HashSet<>();
        for (Path file : configFiles()) {
            Identifier id = Identifier.fromNamespaceAndPath("config", uniquePath(configPath(file), usedPaths));
            Record record = readRecord(file, shortName(id));
            if (record == null) continue;
            boolean shouldLoad = true;
            for (String mod : record.dependencies()) {
                if (!UnifiedPlatform.isModLoaded(mod)) {
                    shouldLoad = false;
                    break;
                }
            }
            if (shouldLoad) CONFIG_SOURCES.add(new Source(id, record, file));
        }

        rebuildEvents();
    }

    public static synchronized List<Source> sources() {
        return List.copyOf(SOURCES);
    }

    public static synchronized List<ScreenEntry> screenEntries() {
        List<ScreenEntry> entries = new ArrayList<>();
        for (Source source : SOURCES) {
            for (int i = 0; i < source.record.entries().size(); i++) {
                entries.add(new ScreenEntry(source, i, source.record.entries().get(i)));
            }
        }
        return entries;
    }

    public static synchronized boolean canCreateConfigSource(String name, String pathOverride) {
        if (name.trim().isEmpty()) return false;
        Path target = configTarget(name, pathOverride);
        return target != null && !Files.exists(target);
    }

    public static synchronized String previewConfigSourcePath(String name) {
        String trimmedName = name.trim();
        if (trimmedName.isEmpty()) return "";
        Path target = configTarget(trimmedName, "");
        if (target == null) return "";
        String path = CONFIG_DIR.relativize(target).toString().replace('\\', '/');
        return path.endsWith(".json") ? path.substring(0, path.length() - ".json".length()) : path;
    }

    public static synchronized Source createConfigSource(String name, String description, String pathOverride) {
        return createConfigSource(name, description, "", pathOverride);
    }

    public static synchronized Source createConfigSource(String name, String description, String iconPath, String pathOverride) {
        String trimmedName = name.trim();
        if (trimmedName.isEmpty()) return null;
        Path target = configTarget(trimmedName, pathOverride);
        if (target == null || Files.exists(target)) return null;
        Component descriptionComponent = description.trim().isEmpty() ? CommonComponents.EMPTY : Component.literal(description.trim());
        Identifier icon = iconPath == null || iconPath.isBlank() ? DEFAULT_ICON : Identifier.tryParse(iconPath.trim());
        if (icon == null) return null;
        if (!writeConfigRecord(target, new Record(Component.literal(trimmedName), descriptionComponent, icon, List.of(), List.of(), "enabled", true))) return null;
        reloadConfigEvents();
        for (Source source : CONFIG_SOURCES) {
            if (source.path.equals(target)) return source;
        }
        return CONFIG_SOURCES.isEmpty() ? null : CONFIG_SOURCES.getLast();
    }

    public static synchronized boolean saveSourceEntries(Source source, List<Record.Entry> entries) {
        if (source == null || !source.isConfig()) return false;
        if (!writeConfigRecord(source.path, new Record(source.record.name(), source.record.description(), source.record.icon(), entries, source.record.dependencies(), source.record.defaultState(), source.record.hasName()))) return false;
        reloadConfigEvents();
        return true;
    }

    public static synchronized boolean importConfigFile(Path file) {
        Record record = readRecord(file, sanitize(stem(file)));
        if (record == null) return false;

        try {
            Files.createDirectories(CONFIG_DIR);
        } catch (IOException exception) {
            LogUtils.getLogger().warn("Failed to create event music config directory: " + CONFIG_DIR, exception);
            return false;
        }

        Path target = uniqueConfigFile(sanitize(stem(file)));
        if (!writeConfigRecord(target, record)) return false;
        reloadConfigEvents();
        return true;
    }

    public static Optional<Event> create(Record.Entry entry, Source source) {
        CategoryType category = byName(CategoryType.CODEC, entry.category());
        SafeIdentifier music = SafeIdentifier.parse(entry.music());
        PriorityType priority = byName(PriorityType.CODEC, entry.priority());

        if (category == null || music == null || priority == null) {
            LogUtils.getLogger().warn("Invalid event music entry in " + source.id + ": " + entry);
            return Optional.empty();
        }

        List<Condition> conditions = new ArrayList<>();
        for (Record.Condition condition : entry.conditions()) {
            Optional<Condition> parsed = condition(condition);
            if (parsed.isEmpty()) return Optional.empty();
            conditions.add(parsed.get());
        }

        return Optional.of(new Event(source.id, category, music, conditions, priority, entry.replace, entry.sustain, entry.constant, Math.max(1, entry.weight())));
    }

    public static Optional<List<Record.Condition>> parseRecordConditions(String value) {
        try {
            JsonElement json = JsonParser.parseString(value);
            return Record.Condition.CODEC.listOf().parse(JsonOps.INSTANCE, json).result();
        } catch (Exception exception) {
            return Optional.empty();
        }
    }

    public static boolean isRegistered(Event event) {
        return VERY_HIGH_PRIORITY.contains(event) || HIGH_PRIORITY.contains(event) || MEDIUM_PRIORITY.contains(event)
                || LOW_PRIORITY.contains(event) || VERY_LOW_PRIORITY.contains(event);
    }

    private static void rebuildEvents() {
        VERY_HIGH_PRIORITY.clear();
        HIGH_PRIORITY.clear();
        MEDIUM_PRIORITY.clear();
        LOW_PRIORITY.clear();
        VERY_LOW_PRIORITY.clear();
        SOURCES.clear();
        SOURCES.addAll(RESOURCE_SOURCES);
        SOURCES.addAll(CONFIG_SOURCES);

        for (Source source : SOURCES) {
            if (!source.isEnabled()) continue;
            for (Record.Entry entry : source.record.entries()) {
                create(entry, source);
            }
        }
    }

    private static List<Path> configFiles() {
        if (!Files.isDirectory(CONFIG_DIR)) return new ArrayList<>();
        try (var stream = Files.walk(CONFIG_DIR)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(Event::isJson)
                    .sorted(Comparator.comparing(path -> path.getFileName().toString(), String.CASE_INSENSITIVE_ORDER))
                    .toList();
        } catch (IOException exception) {
            LogUtils.getLogger().warn("Failed to read event music config directory: " + CONFIG_DIR, exception);
            return new ArrayList<>();
        }
    }

    private static Record readRecord(Path file, String fallbackName) {
        try (Reader reader = Files.newBufferedReader(file)) {
            JsonElement json = JsonParser.parseReader(reader);
            DataResult<Record> parsed = Record.CODEC.parse(JsonOps.INSTANCE, json);
            parsed.error().ifPresent(error -> LogUtils.getLogger().warn("Invalid event music config {}: {}", file, error.message()));
            Record record = parsed.result().orElse(null);
            return record == null || record.hasName() ? record : new Record(Component.literal(fallbackName), record.description(), record.icon(), record.entries(), record.dependencies(), record.defaultState(), false);
        } catch (Exception exception) {
            LogUtils.getLogger().warn("Failed to read event music config: " + file, exception);
            return null;
        }
    }

    private static boolean writeConfigRecord(Path file, Record record) {
        try {
            Files.createDirectories(file.getParent());
        } catch (IOException exception) {
            LogUtils.getLogger().warn("Failed to create event music config directory: " + file.getParent(), exception);
            return false;
        }

        JsonElement json = Record.CODEC.encodeStart(JsonOps.INSTANCE, record).result().orElse(null);
        if (json == null) {
            LogUtils.getLogger().warn("Failed to encode event music config: " + file);
            return false;
        }

        try {
            AtomicFiles.write(file, writer -> GSON.toJson(json, writer));
            return true;
        } catch (IOException exception) {
            LogUtils.getLogger().warn("Failed to write event music config: " + file, exception);
            return false;
        }
    }

    private static Path uniqueConfigFile(String stem) {
        Path target = CONFIG_DIR.resolve(stem + ".json");
        if (!Files.exists(target)) return target;
        for (int i = 2; ; i++) {
            Path suffixed = CONFIG_DIR.resolve(stem + "_" + i + ".json");
            if (!Files.exists(suffixed)) return suffixed;
        }
    }

    private static Path configTarget(String name, String pathOverride) {
        String rawPath = pathOverride.trim().isEmpty() ? sanitize(name) : sanitizePath(pathOverride.trim());
        if (rawPath.isBlank()) return null;
        if (!rawPath.toLowerCase(Locale.ROOT).endsWith(".json")) rawPath += ".json";
        Path target = CONFIG_DIR.resolve(rawPath).normalize();
        Path root = CONFIG_DIR.toAbsolutePath().normalize();
        return target.toAbsolutePath().normalize().startsWith(root) ? target : null;
    }

    private static Optional<Condition> condition(Record.Condition condition) {
        ConditionType type = byName(ConditionType.CODEC, condition.type());

        if (type == null) {
            LogUtils.getLogger().warn("Invalid event music condition: " + condition.type());
            return Optional.empty();
        }

        if (type == ConditionType.ALL_OF || type == ConditionType.ANY_OF || type == ConditionType.NOT) {
            if (!(condition.value instanceof Record.Condition.Value.Conditions(List<Record.Condition> value)) || value.isEmpty()) {
                LogUtils.getLogger().warn("Missing nested event music conditions: " + condition.type());
                return Optional.empty();
            }

            List<Condition> conditions = new ArrayList<>();
            for (Record.Condition nested : value) {
                Optional<Condition> parsed = condition(nested);
                if (parsed.isEmpty()) return Optional.empty();
                conditions.add(parsed.get());
            }
            return Optional.of(new Condition(type, Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), conditions));
        }

        Record.Condition.Value value = condition.value();
        Optional<String> stringValue = Optional.empty();
        Optional<Identifier> idValue = Optional.empty();
        Optional<Integer> intValue = Optional.empty();
        Optional<Float> floatValue = Optional.empty();
        Optional<TimeCondition> timeValue = Optional.empty();
        Optional<WeatherCondition> weatherValue = Optional.empty();
        Optional<GameModeCondition> gameModeValue = Optional.empty();
        Optional<PlayerCondition> playerValue = Optional.empty();
        Optional<DifficultyCondition> difficultyValue = Optional.empty();
        Optional<SpecialCondition> specialValue = Optional.empty();

        if (type == ConditionType.BELOW_Y || type == ConditionType.PVE_SCORE || type == ConditionType.PVP_SCORE) {
            if (!(value instanceof Record.Condition.Value.Integer(int integer))) return Optional.empty();
            intValue = Optional.of(integer);
        }
        else if (type == ConditionType.RANDOM_CHANCE) {
            float conditionFloat;
            if (value instanceof Record.Condition.Value.Float(float decimal)) conditionFloat = decimal;
            else if (value instanceof Record.Condition.Value.Integer(int whole)) conditionFloat = whole;
            else return Optional.empty();
            if (conditionFloat < 0F || conditionFloat > 1F) {
                LogUtils.getLogger().warn("Random chance must be between 0 and 1, was: " + conditionFloat);
                return Optional.empty();
            }
            floatValue = Optional.of(conditionFloat);
        } else {
            if (!(value instanceof Record.Condition.Value.String(String string))) return Optional.empty();

            if (type == ConditionType.MOD_LOADED || type == ConditionType.BOSSBAR || type == ConditionType.BELOW_VERSION || type == ConditionType.NEAR_POSITION) {
                if (string.isBlank()) return Optional.empty();
                if (type == ConditionType.NEAR_POSITION && EventHelper.NearPosition.parse(string) == null) {
                    LogUtils.getLogger().warn("Invalid near_position value, expected \"x, z, radius\": " + string);
                    return Optional.empty();
                }
                stringValue = Optional.of(string);
            } else if (type == ConditionType.TIME) {
                TimeCondition time = byName(TimeCondition.CODEC, string);
                if (time == null) return Optional.empty();
                timeValue = Optional.of(time);
            } else if (type == ConditionType.WEATHER) {
                WeatherCondition weather = byName(WeatherCondition.CODEC, string);
                if (weather == null) return Optional.empty();
                weatherValue = Optional.of(weather);
            } else if (type == ConditionType.GAME_MODE) {
                GameModeCondition gameMode = byName(GameModeCondition.CODEC, string);
                if (gameMode == null) return Optional.empty();
                gameModeValue = Optional.of(gameMode);
            } else if (type == ConditionType.PLAYER) {
                PlayerCondition player = byName(PlayerCondition.CODEC, string);
                if (player == null) return Optional.empty();
                playerValue = Optional.of(player);
            }  else if (type == ConditionType.DIFFICULTY) {
                DifficultyCondition difficulty = byName(DifficultyCondition.CODEC, string);
                if (difficulty == null) return Optional.empty();
                difficultyValue = Optional.of(difficulty);
            } else if (type == ConditionType.SPECIAL) {
                SpecialCondition event = byName(SpecialCondition.CODEC, string);
                if (event == null) return Optional.empty();
                specialValue = Optional.of(event);
            } else {
                Identifier id = Identifier.tryParse(string);
                if (id == null) return Optional.empty();
                idValue = Optional.of(id);
            }
        }

        return Optional.of(new Condition(type, stringValue, idValue, intValue, floatValue, timeValue, weatherValue, gameModeValue, playerValue, difficultyValue, specialValue, List.of()));
    }

    private static <E extends Enum<E> & StringRepresentable> @Nullable E byName(StringRepresentable.EnumCodec<E> codec, String name) {
        return codec.byName(name.toLowerCase(Locale.ROOT));
    }

    private static DefaultState defaultState(String defaultState) {
        return switch (defaultState.toLowerCase(Locale.ROOT)) {
            case "disabled" -> DefaultState.DISABLED;
            case "enabled" -> DefaultState.ENABLED;
            default -> DefaultState.ENABLED;
        };
    }

    public static boolean isKnownConditionType(String type) {
        return byName(ConditionType.CODEC, type) != null;
    }

    public static boolean isValidStringConditionValue(String type, String value) {
        ConditionType conditionType = byName(ConditionType.CODEC, type);
        if (conditionType == null) return false;
        return switch (conditionType) {
            case TIME -> byName(TimeCondition.CODEC, value) != null;
            case WEATHER -> byName(WeatherCondition.CODEC, value) != null;
            case GAME_MODE -> byName(GameModeCondition.CODEC, value) != null;
            case PLAYER -> byName(PlayerCondition.CODEC, value) != null;
            case DIFFICULTY -> byName(DifficultyCondition.CODEC, value) != null;
            case SPECIAL -> byName(SpecialCondition.CODEC, value) != null;
            default -> true;
        };
    }

    private static boolean isJson(Path path) {
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json");
    }

    private static String stem(Path path) {
        String fileName = path.getFileName().toString();
        return fileName.substring(0, fileName.length() - ".json".length());
    }

    private static String configPath(Path file) {
        String value = CONFIG_DIR.relativize(file).toString().replace('\\', '/');
        return sanitizePath(value.substring(0, value.length() - ".json".length()));
    }

    private static String sanitize(String value) {
        String sanitized = value.toLowerCase(Locale.ROOT).replaceAll("\\s+", "_").replaceAll("[^a-z0-9._-]", "");
        if (sanitized.isBlank()) return "events";
        return sanitized;
    }

    private static String sanitizePath(String value) {
        String sanitized = value.toLowerCase(Locale.ROOT).replace('\\', '/').replaceAll("\\s+", "_").replaceAll("[^a-z0-9._/-]", "");
        while (sanitized.startsWith("/")) sanitized = sanitized.substring(1);
        return Arrays.stream(sanitized.split("/"))
                .filter(part -> !part.isBlank() && !part.equals(".") && !part.equals(".."))
                .map(Event::sanitize)
                .collect(java.util.stream.Collectors.joining("/"));
    }

    private static String uniquePath(String path, Set<String> usedPaths) {
        if (usedPaths.add(path)) return path;
        for (int i = 2; ; i++) {
            String suffixed = path + "_" + i;
            if (usedPaths.add(suffixed)) return suffixed;
        }
    }

    private static String shortName(Identifier id) {
        String path = id.getPath();
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    public enum PriorityType implements StringRepresentable {
        VERY_LOW("very_low"),
        LOW("low"),
        MEDIUM("medium"),
        HIGH("high"),
        VERY_HIGH("very_high");

        public static final EnumCodec<PriorityType> CODEC = StringRepresentable.fromEnum(PriorityType::values);

        private final String string;

        PriorityType(String string) {
            this.string = string;
        }

        @Override
        public @NonNull String getSerializedName() {
            return this.string;
        }
    }

    public enum CategoryType implements StringRepresentable {
        ALBUM("album"),
        PLAYLIST("playlist"),
        POOL("pool"),
        TRACK("track"),
        DISC("disc");

        public static final EnumCodec<CategoryType> CODEC = StringRepresentable.fromEnum(CategoryType::values);

        private final String string;

        CategoryType(String string) {
            this.string = string;
        }

        @Override
        public @NonNull String getSerializedName() {
            return this.string;
        }
    }

    public enum ConditionType implements StringRepresentable {
        DIMENSION("dimension"),
        BIOME("biome"),
        BIOME_TAG("biome_tag"),
        STRUCTURE("structure"),
        STRUCTURE_TAG("structure_tag"),
        TIME("time"),
        WEATHER("weather"),
        GAME_MODE("game_mode"),
        BELOW_Y("below_y"),
        SPECIAL("special"),
        ALL_OF("all_of"),
        ANY_OF("any_of"),
        NOT("not"),
        MOD_LOADED("mod_loaded"),
        RANDOM_CHANCE("random_chance"),
        BOSSBAR("bossbar"),
        BELOW_VERSION("below_version"),
        ALBUM_LOADED("album_loaded"),
        RIDDEN_ENTITY("ridden_entity"),
        RIDDEN_ENTITY_TAG("ridden_entity_tag"),
        PVE_SCORE("pve_score"),
        PVP_SCORE("pvp_score"),
        PLAYER("player"),
        DIFFICULTY("difficulty"),
        NEAR_POSITION("near_position");

        public static final EnumCodec<ConditionType> CODEC = StringRepresentable.fromEnum(ConditionType::values);

        private final String string;

        ConditionType(String string) {
            this.string = string;
        }

        @Override
        public @NonNull String getSerializedName() {
            return this.string;
        }
    }

    public enum TimeCondition implements StringRepresentable {
        DAY("day"),
        NIGHT("night"),
        SUNRISE("sunrise"),
        SUNSET("sunset");

        public static final EnumCodec<TimeCondition> CODEC = StringRepresentable.fromEnum(TimeCondition::values);

        private final String string;

        TimeCondition(String string) {
            this.string = string;
        }

        @Override
        public @NonNull String getSerializedName() {
            return this.string;
        }
    }

    public enum WeatherCondition implements StringRepresentable {
        CLEAR("clear"),
        RAIN("rain"),
        THUNDER("thunder");

        public static final EnumCodec<WeatherCondition> CODEC = StringRepresentable.fromEnum(WeatherCondition::values);

        private final String string;

        WeatherCondition(String string) {
            this.string = string;
        }

        @Override
        public @NonNull String getSerializedName() {
            return this.string;
        }
    }

    public enum GameModeCondition implements StringRepresentable {
        SURVIVAL("survival"),
        CREATIVE("creative"),
        ADVENTURE("adventure"),
        SPECTATOR("spectator");

        public static final EnumCodec<GameModeCondition> CODEC = StringRepresentable.fromEnum(GameModeCondition::values);

        private final String string;

        GameModeCondition(String string) {
            this.string = string;
        }

        @Override
        public @NonNull String getSerializedName() {
            return this.string;
        }
    }

    public enum PlayerCondition implements StringRepresentable {
        UNDER_WATER("under_water"),
        UNDER_GROUND("under_ground"),
        IN_RAIN("in_rain"),
        GLIDING("gliding"),
        ON_RAILS("on_rails");

        public static final EnumCodec<PlayerCondition> CODEC = StringRepresentable.fromEnum(PlayerCondition::values);

        private final String string;

        PlayerCondition(String string) {
            this.string = string;
        }

        @Override
        public @NonNull String getSerializedName() {
            return this.string;
        }
    }

    public enum SpecialCondition implements StringRepresentable {
        MENU("menu"),
        CREDITS("credits"),
        END_PORTAL_LIT("end_portal_lit"),
        HARDCORE("hardcore");

        public static final EnumCodec<SpecialCondition> CODEC = StringRepresentable.fromEnum(SpecialCondition::values);

        private final String string;

        SpecialCondition(String string) {
            this.string = string;
        }

        @Override
        public @NonNull String getSerializedName() {
            return this.string;
        }
    }

    public enum DifficultyCondition implements StringRepresentable {
        PEACEFUL("peaceful"),
        EASY("easy"),
        NORMAL("normal"),
        HARD("hard");

        public static final EnumCodec<DifficultyCondition> CODEC = StringRepresentable.fromEnum(DifficultyCondition::values);

        private final String string;

        DifficultyCondition(String string) {
            this.string = string;
        }

        @Override
        public @NonNull String getSerializedName() {
            return this.string;
        }
    }

    private enum DefaultState {
        ENABLED,
        DISABLED
    }

    public static class Source {
        public final Identifier id;
        public final Record record;
        public final Path path;

        private Source(Identifier id, Record record, Path path) {
            this.id = id;
            this.record = record;
            this.path = path;
        }

        public boolean isConfig() {
            return this.path != null;
        }

        public Identifier icon() {
            return this.record.icon();
        }

        public boolean isEnabled() {
            MaMDataConfig.Events events = MaMDataConfig.get().events;
            String id = this.id.toString();
            if (isDefaultDisabled()) {
                return events.enabled.contains(id);
            }
            return !events.disabled.contains(id);
        }

        public void setEnabled(boolean enabled) {
            applyEnabled(MaMDataConfig.get(), enabled);
            AutoConfig.getConfigHolder(MaMDataConfig.class).save();
            rebuildEvents();
        }

        public boolean isDefaultState() {
            return isEnabled() == defaultEnabled();
        }

        public static void setEnabled(Collection<Source> sources, boolean enabled) {
            if (sources.isEmpty()) return;
            MaMDataConfig config = MaMDataConfig.get();
            for (Source source : sources) source.applyEnabled(config, enabled);
            AutoConfig.getConfigHolder(MaMDataConfig.class).save();
            rebuildEvents();
        }

        public static void resetToDefault(Collection<Source> sources) {
            if (sources.isEmpty()) return;
            MaMDataConfig config = MaMDataConfig.get();
            for (Source source : sources) {
                String id = source.id.toString();
                config.events.enabled.remove(id);
                config.events.disabled.remove(id);
            }
            AutoConfig.getConfigHolder(MaMDataConfig.class).save();
            rebuildEvents();
        }

        private void applyEnabled(MaMDataConfig config, boolean enabled) {
            String id = this.id.toString();
            config.events.enabled.remove(id);
            config.events.disabled.remove(id);
            if (enabled != defaultEnabled()) {
                if (enabled) {
                    config.events.enabled.add(id);
                } else {
                    config.events.disabled.add(id);
                }
            }
        }

        public boolean deleteConfig() {
            if (!isConfig()) return false;
            try {
                if (Files.deleteIfExists(this.path)) {
                    MaMDataConfig config = MaMDataConfig.get();
                    String id = this.id.toString();
                    config.events.disabled.remove(id);
                    config.events.enabled.remove(id);
                    AutoConfig.getConfigHolder(MaMDataConfig.class).save();
                    reloadConfigEvents();
                    return true;
                }
            } catch (IOException exception) {
                LogUtils.getLogger().warn("Failed to delete event music config: " + this.path, exception);
            }
            return false;
        }

        private boolean isDefaultDisabled() {
            return !defaultEnabled();
        }

        private boolean defaultEnabled() {
            return defaultState(this.record.defaultState()) != DefaultState.DISABLED;
        }
    }

    public record ScreenEntry(Source source, int index, Record.Entry entry) {}

    public record Record(Component name, Component description, Identifier icon, List<Entry> entries, List<String> dependencies, String defaultState, boolean hasName) {
        public static final Codec<Record> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                ComponentSerialization.CODEC.optionalFieldOf("name").forGetter(record -> record.hasName ? Optional.of(record.name) : Optional.empty()),
                ComponentSerialization.CODEC.optionalFieldOf("description", CommonComponents.EMPTY).forGetter(Record::description),
                Identifier.CODEC.optionalFieldOf("icon", DEFAULT_ICON).forGetter(Record::icon),
                Entry.CODEC.listOf().fieldOf("entries").forGetter(Record::entries),
                Codec.STRING.listOf().optionalFieldOf("dependencies", List.of()).forGetter(Record::dependencies),
                Codec.STRING.optionalFieldOf("default", "enabled").forGetter(Record::defaultState)
        ).apply(instance, (name, description, icon, entries, dependencies, defaultState) -> new Record(name.orElse(Component.empty()), description, icon, entries, dependencies, defaultState, name.isPresent())));

        public Record(Component name, Component description, Identifier icon, List<String> dependencies, List<Entry> entries) {
            this(name, description, icon, entries, dependencies, "enabled", true);
        }

        public Record(Component name, Component description, List<String> dependencies, List<Entry> entries) {
            this(name, description, DEFAULT_ICON, entries, dependencies, "enabled", true);
        }

        public Record(Component name, Component description, List<Entry> entries, List<String> dependencies, String defaultState, boolean hasName) {
            this(name, description, DEFAULT_ICON, entries, dependencies, defaultState, hasName);
        }

        public record Entry(String category, String music, List<Condition> conditions, String priority, boolean replace, boolean sustain, boolean constant, int weight) {
            private static final Codec<Entry> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.STRING.fieldOf("category").forGetter(Entry::category),
                    Codec.STRING.fieldOf("music").forGetter(Entry::music),
                    Condition.CODEC.listOf().fieldOf("conditions").forGetter(Entry::conditions),
                    Codec.STRING.optionalFieldOf("priority", "low").forGetter(Entry::priority),
                    Codec.BOOL.optionalFieldOf("replace", false).forGetter(Entry::replace),
                    Codec.BOOL.optionalFieldOf("sustain", true).forGetter(Entry::sustain),
                    Codec.BOOL.optionalFieldOf("constant", false).forGetter(Entry::constant),
                    Codec.INT.optionalFieldOf("weight", 1).forGetter(Entry::weight)
            ).apply(instance, Entry::new));
        }

        public record Condition(String type, Value value) {
            public static final Codec<Condition> CODEC = Codec.recursive("SpecialCondition", self -> {
                Codec<Integer> wholeNumber = Codec.of(Codec.INT, Codec.DOUBLE.comapFlatMap(
                        number -> number == Math.rint(number) && Math.abs(number) <= Integer.MAX_VALUE
                                ? DataResult.success((int) (double) number)
                                : DataResult.error(() -> "Not a whole number: " + number),
                        Integer::doubleValue
                ));
                Codec<Value> valueCodec = Codec.either(
                        Codec.either(
                                Codec.either(Codec.STRING, wholeNumber),
                                Codec.FLOAT
                        ),
                        self.listOf()
                ).xmap(
                        either -> either.map(
                                scalar -> scalar.map(
                                        stringOrInt -> stringOrInt.map(Value.String::new, Value.Integer::new),
                                        Value.Float::new
                                ),
                                Value.Conditions::new
                        ),
                        value -> {
                            if (value instanceof Value.String(String stringValue)) {
                                return Either.left(Either.left(Either.left(stringValue)));
                            }
                            if (value instanceof Value.Integer(int integerValue)) {
                                return Either.left(Either.left(Either.right(integerValue)));
                            }
                            if (value instanceof Value.Float(float floatValue)) {
                                return Either.left(Either.right(floatValue));
                            }
                            if (value instanceof Value.Conditions(List<Condition> conditionsValue)) {
                                return Either.right(conditionsValue);
                            }
                            throw new IllegalStateException("Unknown condition value: " + value);
                        }
                );

                return RecordCodecBuilder.create(instance -> instance.group(
                        Codec.STRING.fieldOf("type").forGetter(Condition::type),
                        valueCodec.fieldOf("value").forGetter(Condition::value)
                ).apply(instance, Condition::new));
            });

            public sealed interface Value permits Value.String, Value.Integer, Value.Float, Value.Conditions {
                record String(java.lang.String value) implements Value {}
                record Integer(int value) implements Value {}
                record Float(float value) implements Value {}
                record Conditions(List<Condition> value) implements Value {}
            }
        }
    }

    public record Condition(
            ConditionType type,
            Optional<String> stringValue,
            Optional<Identifier> idValue,
            Optional<Integer> intValue,
            Optional<Float> floatValue,
            Optional<TimeCondition> timeValue,
            Optional<WeatherCondition> weatherValue,
            Optional<GameModeCondition> gameModeValue,
            Optional<PlayerCondition> playerValue,
            Optional<DifficultyCondition> difficultyValue,
            Optional<SpecialCondition> specialValue,
            List<Condition> conditions
    ) {}
}

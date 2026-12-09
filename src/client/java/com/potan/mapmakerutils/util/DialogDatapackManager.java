package com.potan.mapmakerutils.util;

import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import com.potan.mapmakerutils.util.DialogJsonGenerator.DialogModel;
import net.minecraft.client.Minecraft;
import net.minecraft.SharedConstants;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.dialog.Dialog;
import net.minecraft.world.level.storage.LevelResource;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeSet;
import java.util.List;

public class DialogDatapackManager {

    public static class SaveResult {
        private final boolean success;
        private final String errorMessage;
        private final boolean hotSwapped;
        private final String hotSwapError;

        public SaveResult(boolean success, String errorMessage, boolean hotSwapped, String hotSwapError) {
            this.success = success;
            this.errorMessage = errorMessage;
            this.hotSwapped = hotSwapped;
            this.hotSwapError = hotSwapError;
        }

        public boolean isSuccess() { return success; }
        public String getErrorMessage() { return errorMessage; }
        public boolean isHotSwapped() { return hotSwapped; }
        public String getHotSwapError() { return hotSwapError; }

        public static SaveResult failure(String errorMessage) {
            return new SaveResult(false, errorMessage, false, null);
        }

        public static SaveResult success(boolean hotSwapped, String hotSwapError) {
            return new SaveResult(true, null, hotSwapped, hotSwapError);
        }
    }

    public static class LoadResult {
        private final boolean success;
        private final String errorMessage;
        private final String json;
        private final String namespace;
        private final String filename;
        private final String datapackName;

        private LoadResult(boolean success, String errorMessage, String json, String namespace, String filename, String datapackName) {
            this.success = success;
            this.errorMessage = errorMessage;
            this.json = json;
            this.namespace = namespace;
            this.filename = filename;
            this.datapackName = datapackName;
        }

        public boolean isSuccess() { return success; }
        public String getErrorMessage() { return errorMessage; }
        public String getJson() { return json; }
        public String getNamespace() { return namespace; }
        public String getFilename() { return filename; }
        public String getDatapackName() { return datapackName; }

        public static LoadResult failure(String errorMessage) {
            return new LoadResult(false, errorMessage, null, null, null, null);
        }

        public static LoadResult success(String json, String namespace, String filename, String datapackName) {
            return new LoadResult(true, null, json, namespace, filename, datapackName);
        }
    }

    public static List<String> scanExistingDialogs(IntegratedServer server) {
        if (server == null) return List.of();

        var dialogs = new TreeSet<String>();
        server.registryAccess().lookupOrThrow(Registries.DIALOG).keySet()
                .forEach(id -> dialogs.add(id.toString()));

        File[] datapacks = server.getWorldPath(LevelResource.DATAPACK_DIR).toFile().listFiles();
        if (datapacks == null) return List.copyOf(dialogs);
        for (File pack : datapacks) {
            Path data = pack.toPath().resolve("data");
            if (!Files.isDirectory(data)) continue;
            try (var files = Files.walk(data)) {
                files.filter(Files::isRegularFile).forEach(file -> {
                    Path relative = data.relativize(file);
                    if (relative.getNameCount() >= 3 && relative.getName(1).toString().equals("dialog")) {
                        String name = relative.subpath(2, relative.getNameCount()).toString().replace('\\', '/');
                        if (name.endsWith(".json")) {
                            dialogs.add(relative.getName(0) + ":" + name.substring(0, name.length() - 5));
                        }
                    }
                });
            } catch (java.io.IOException | java.io.UncheckedIOException ignored) {
                // Still list dialogs available in the active registry and other packs.
            }
        }
        return List.copyOf(dialogs);
    }

    public static LoadResult loadDialog(IntegratedServer server, String dialogId) {
        if (server == null) {
            return LoadResult.failure("Integrated server is not running.");
        }

        int separator = dialogId.indexOf(':');
        String ns = separator < 0 ? "my_datapack" : dialogId.substring(0, separator);
        String fn = separator < 0 ? dialogId : dialogId.substring(separator + 1);

        try {
            Path datapackDir = server.getWorldPath(LevelResource.DATAPACK_DIR);
            String defaultPack = "mapmakerutils_generated";
            if (!isSafeDestination(ns, fn, defaultPack)) {
                return LoadResult.failure("Invalid dialog ID.");
            }

            var id = Identifier.fromNamespaceAndPath(ns, fn);
            var file = DialogPackValidation.DIALOG_FILES.idToFile(id);
            var relative = Path.of("data", ns, file.getPath());
            try (var resources = activeResources(server)) {
                var effective = resources.getResource(file);
                if (effective.isPresent()) {
                    var resource = effective.get();
                    String json = resource.readAllAsString();
                    String packId = resource.sourcePackId();
                    if (packId.startsWith("file/")) {
                        String name = packId.substring("file/".length());
                        Path localFile = datapackDir.resolve(name).resolve(relative);
                        if (isSafeDestination(ns, fn, name) && Files.isRegularFile(localFile)
                                && json.equals(Files.readString(localFile))) {
                            return LoadResult.success(json, ns, fn, name);
                        }
                    }
                    return LoadResult.success(json, ns, fn, defaultPack);
                }
            }

            if (Files.isDirectory(datapackDir)) {
                try (var entries = Files.list(datapackDir)) {
                    var drafts = entries.filter(path -> isSafeDestination(ns, fn, path.getFileName().toString()))
                            .filter(path -> Files.isRegularFile(path.resolve(relative))).limit(2).toList();
                    if (drafts.size() > 1) {
                        return LoadResult.failure("Multiple inactive packs define " + id + ". Enable the pack to edit.");
                    }
                    if (!drafts.isEmpty()) {
                        var draft = drafts.getFirst();
                        return LoadResult.success(Files.readString(draft.resolve(relative)), ns, fn, draft.getFileName().toString());
                    }
                }
            }
            var access = server.registryAccess();
            var registered = access.lookupOrThrow(Registries.DIALOG).get(id);
            String json = registered.isPresent()
                    ? Dialog.DIRECT_CODEC.encodeStart(RegistryOps.create(JsonOps.INSTANCE, access), registered.get().value())
                            .getOrThrow().toString()
                    : null;
            return LoadResult.success(json, ns, fn, defaultPack);
        } catch (Exception e) {
            return LoadResult.failure(e.getMessage());
        }
    }

    private static MultiPackResourceManager activeResources(IntegratedServer server) {
        return new MultiPackResourceManager(PackType.SERVER_DATA, server.getPackRepository().openAllSelected());
    }

    public static boolean doesDatapackExist(IntegratedServer server, String datapackName) {
        if (server == null) return false;
        try {
            Path datapackDir = server.getWorldPath(LevelResource.DATAPACK_DIR);
            Path targetDatapack = datapackDir.resolve(datapackName);
            return Files.exists(targetDatapack);
        } catch (Exception e) {
            return false;
        }
    }

    public static SaveResult saveToDatapack(
            IntegratedServer server,
            String namespace,
            String filename,
            String datapackName,
            DialogModel model
    ) {
        return saveToDatapack(server, namespace, filename, datapackName, DialogJsonGenerator.serialize(model, true));
    }

    public static SaveResult saveToDatapack(
            IntegratedServer server, String namespace, String filename, String datapackName, String json
    ) {
        if (server == null) {
            return SaveResult.failure("Saving dialogs is available in singleplayer worlds only.");
        }

        if (!isSafeDestination(namespace, filename, datapackName)) {
            return SaveResult.failure("Invalid dialog ID or data pack folder.");
        }

        Path targetDatapack = server.getWorldPath(LevelResource.DATAPACK_DIR).resolve(datapackName);
        String packId = "file/" + datapackName;
        var id = Identifier.fromNamespaceAndPath(namespace, filename);
        try {
            DialogPackValidation.validate(server, targetDatapack, packId, id, json);
        } catch (RuntimeException e) {
            return SaveResult.failure("Minecraft rejected the dialog for this pack: " + e.getMessage());
        }

        try {
            Path dialogDir = targetDatapack.resolve("data").resolve(namespace).resolve("dialog");

            Path targetFile = dialogDir.resolve(filename + ".json");
            Files.createDirectories(targetFile.getParent());

            // Write pack.mcmeta if not present
            Path mcmeta = targetDatapack.resolve("pack.mcmeta");
            if (!Files.exists(mcmeta)) {
                var packVersion = SharedConstants.getCurrentVersion().packVersion(PackType.SERVER_DATA);
                String format = "[" + packVersion.major() + "," + packVersion.minor() + "]";
                String desc = "{\"pack\":{\"min_format\":" + format + ",\"max_format\":" + format
                        + ",\"description\":\"Generated by MapMakerUtils Dialog Editor\"}}";
                Files.writeString(mcmeta, desc);
            }

            Files.writeString(targetFile, json);

            try (var resources = activeResources(server)) {
                var effective = resources.getResource(DialogPackValidation.DIALOG_FILES.idToFile(id));
                if (effective.isPresent() && (!effective.get().sourcePackId().equals(packId)
                        || !json.equals(effective.get().readAllAsString()))) {
                    return SaveResult.success(false, "Another active pack or overlay provides " + id + ".");
                }

                var serverAccess = server.registryAccess();
                Dialog serverDialog = DialogEditorValidator.decodeDialog(json, serverAccess);
                var level = Minecraft.getInstance().level;
                if (level != null) {
                    var clientAccess = level.registryAccess();
                    Dialog clientDialog = DialogEditorValidator.decodeDialog(json, clientAccess);
                    hotSwapRegistry(clientAccess.lookupOrThrow(Registries.DIALOG), clientDialog, id.toString());
                }
                hotSwapRegistry(serverAccess.lookupOrThrow(Registries.DIALOG), serverDialog, id.toString());
                return SaveResult.success(true, null);
            } catch (Exception e) {
                return SaveResult.success(false, "The file passed pack validation. Reopen the world with the pack enabled to apply it. "
                        + e.getMessage());
            }
        } catch (Exception e) {
            return SaveResult.failure("Failed to save file: " + e.getMessage());
        }
    }

    public static boolean isSafeDestination(String namespace, String filename, String datapackName) {
        if (!namespace.matches("[a-z0-9_.-]+") || !filename.matches("[a-z0-9_./-]+")
                || !datapackName.matches("[a-zA-Z0-9_.-]+")) {
            return false;
        }
        if (namespace.endsWith(".") || datapackName.endsWith(".")) return false;
        String[] segments = filename.split("/", -1);
        for (int i = 0; i < segments.length; i++) {
            String segment = segments[i];
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")
                    || (i < segments.length - 1 && segment.endsWith("."))) return false;
        }
        return true;
    }

    private static void hotSwapRegistry(
            Registry<net.minecraft.server.dialog.Dialog> registry,
            net.minecraft.server.dialog.Dialog parsedDialog,
            String dialogIdStr
    ) throws Exception {
        if (registry instanceof MappedRegistry) {
            MappedRegistry<net.minecraft.server.dialog.Dialog> mappedRegistry =
                    (MappedRegistry<net.minecraft.server.dialog.Dialog>) registry;

            java.lang.reflect.Field frozenField = MappedRegistry.class.getDeclaredField("frozen");
            frozenField.setAccessible(true);
            boolean wasFrozen = frozenField.getBoolean(mappedRegistry);
            frozenField.setBoolean(mappedRegistry, false);

            try {
                ResourceKey<net.minecraft.server.dialog.Dialog> resourceKey = ResourceKey.create(
                        Registries.DIALOG,
                        Identifier.parse(dialogIdStr)
                );

                java.util.Optional<Holder.Reference<net.minecraft.server.dialog.Dialog>> existingHolder =
                        mappedRegistry.get(Identifier.parse(dialogIdStr));

                if (existingHolder.isPresent()) {
                    Holder.Reference<net.minecraft.server.dialog.Dialog> holderRef = existingHolder.get();
                    net.minecraft.server.dialog.Dialog existingValue = holderRef.value();

                    java.lang.reflect.Field toIdField = MappedRegistry.class.getDeclaredField("toId");
                    toIdField.setAccessible(true);
                    java.util.Map<net.minecraft.server.dialog.Dialog, Integer> toIdMap =
                            (java.util.Map<net.minecraft.server.dialog.Dialog, Integer>) toIdField.get(mappedRegistry);

                    java.lang.reflect.Field byValueField = MappedRegistry.class.getDeclaredField("byValue");
                    byValueField.setAccessible(true);
                    java.util.Map<net.minecraft.server.dialog.Dialog, Holder.Reference<net.minecraft.server.dialog.Dialog>> byValueMap =
                            (java.util.Map<net.minecraft.server.dialog.Dialog, Holder.Reference<net.minecraft.server.dialog.Dialog>>) byValueField.get(mappedRegistry);

                    int intId = -1;
                    if (existingValue != null) {
                        intId = mappedRegistry.getId(existingValue);
                    }
                    if (intId == -1) {
                        try {
                            java.lang.reflect.Field byIdField = MappedRegistry.class.getDeclaredField("byId");
                            byIdField.setAccessible(true);
                            java.util.List<?> byIdList = (java.util.List<?>) byIdField.get(mappedRegistry);
                            intId = byIdList.indexOf(holderRef);
                        } catch (Exception ex) {
                            ex.printStackTrace();
                        }
                    }

                    if (existingValue != null) {
                        toIdMap.remove(existingValue);
                        byValueMap.remove(existingValue);
                    }

                    if (intId != -1) {
                        toIdMap.put(parsedDialog, intId);
                    }
                    byValueMap.put(parsedDialog, holderRef);

                    java.lang.reflect.Field valueField = Holder.Reference.class.getDeclaredField("value");
                    valueField.setAccessible(true);
                    valueField.set(holderRef, parsedDialog);
                } else {
                    mappedRegistry.register(
                            resourceKey,
                            parsedDialog,
                            new RegistrationInfo(
                                    java.util.Optional.empty(),
                                    Lifecycle.stable()
                            )
                    );
                }
            } finally {
                frozenField.setBoolean(mappedRegistry, wasFrozen);
            }
        }
    }
}

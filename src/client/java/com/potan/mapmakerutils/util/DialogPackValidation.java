package com.potan.mapmakerutils.util;

import com.potan.mapmakerutils.RegistryValidationDiagnostics;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.server.packs.resources.MultiPackResourceManager;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionException;

final class DialogPackValidation {
    static final FileToIdConverter DIALOG_FILES = FileToIdConverter.registry(Registries.DIALOG);
    private static final List<RegistryDataLoader.RegistryData<?>> DIALOG_REGISTRY =
            RegistryDataLoader.WORLD_REGISTRIES.stream().filter(data -> data.key().equals(Registries.DIALOG)).toList();

    private DialogPackValidation() {}

    static void validate(IntegratedServer server, Path target, String packId, Identifier id, String json) {
        DialogEditorValidator.parseDialogJson(json);
        Pack targetPack = null;
        if (Files.exists(target.resolve(PackResources.PACK_META))) {
            targetPack = Pack.readMetaAndCreate(location(packId), new PathPackResources.PathResourcesSupplier(target),
                    PackType.SERVER_DATA, new PackSelectionConfig(false, Pack.Position.TOP, false));
            if (targetPack == null) throw new IllegalArgumentException("Invalid pack.mcmeta in " + packId);
        }

        var repository = server.getPackRepository();
        List<PackResources> packs = new ArrayList<>();
        for (Pack selected : repository.getSelectedPacks()) {
            Pack pack = targetPack != null && selected.getId().equals(packId) ? targetPack : selected;
            pack.open().forEach(packs::add);
        }
        if (!repository.getSelectedIds().contains(packId)) {
            if (targetPack == null) packs.add(new PathPackResources(location(packId), target));
            else targetPack.open().forEach(packs::add);
        }
        // Validate this version of the file even when another pack overrides its ID in the world.
        packs.add(new Candidate(target, DIALOG_FILES.idToFile(id), json));

        List<HolderLookup.RegistryLookup<?>> context = server.registryAccess().listRegistries()
                .filter(registry -> !registry.key().equals(Registries.DIALOG)).toList();
        try (var diagnostics = new RegistryValidationDiagnostics();
             var resources = new MultiPackResourceManager(PackType.SERVER_DATA, packs)) {
            try {
                var result = RegistryDataLoader.load(resources, context, DIALOG_REGISTRY, Runnable::run).join();
                result.lookupOrThrow(Registries.DIALOG).get(id)
                        .orElseThrow(() -> new IllegalArgumentException("The candidate dialog did not load: " + id));
            } catch (CompletionException e) {
                Throwable cause = e.getCause();
                throw new IllegalArgumentException(diagnostics.message(cause.getMessage()), cause);
            }
        }
    }

    private static PackLocationInfo location(String id) {
        return new PackLocationInfo(id, Component.literal(id), PackSource.WORLD, Optional.empty());
    }

    private static final class Candidate extends PathPackResources {
        private final Identifier file;
        private final byte[] content;

        Candidate(Path root, Identifier file, String json) {
            super(DialogPackValidation.location("mapmakerutils_dialog_candidate"), root);
            this.file = file;
            this.content = json.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public IoSupplier<InputStream> getRootResource(String... path) {
            return null;
        }

        @Override
        public Set<String> getNamespaces(PackType type) {
            return type == PackType.SERVER_DATA ? Set.of(file.getNamespace()) : Set.of();
        }

        @Override
        public IoSupplier<InputStream> getResource(PackType type, Identifier id) {
            return type == PackType.SERVER_DATA && file.equals(id) ? () -> new ByteArrayInputStream(content) : null;
        }

        @Override
        public void listResources(PackType type, String namespace, String path, ResourceOutput output) {
            if (type == PackType.SERVER_DATA && file.getNamespace().equals(namespace)
                    && file.getPath().startsWith(path + "/")) {
                output.accept(file, () -> new ByteArrayInputStream(content));
            }
        }
    }
}

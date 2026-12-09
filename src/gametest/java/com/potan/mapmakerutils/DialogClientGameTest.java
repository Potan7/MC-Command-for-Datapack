package com.potan.mapmakerutils;

import com.google.gson.JsonParser;
import com.potan.mapmakerutils.screen.DialogEditorScreen;
import com.potan.mapmakerutils.util.DialogDatapackManager;
import com.potan.mapmakerutils.util.DialogJsonGenerator;
import com.potan.mapmakerutils.util.DialogJsonGenerator.BodyElement;
import com.potan.mapmakerutils.util.DialogJsonGenerator.DialogModel;
import com.potan.mapmakerutils.util.DialogJsonGenerator.InputControl;
import com.potan.mapmakerutils.util.DialogJsonGenerator.Option;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.screens.dialog.SimpleDialogScreen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;

public class DialogClientGameTest implements FabricClientGameTest {
    private static final String FORMAT = """
            {"pack":{"description":"Dialog tests","min_format":[129,0],"max_format":[129,0]}}
            """;
    private static final String DEPENDENT = """
            {"type":"dialog_list","title":"Dependent","dialogs":["dialog_test:later"]}
            """;
    private final List<String> failures = new ArrayList<>();

    @Override
    public void runTest(ClientGameTestContext context) {
        try {
            TestWorldSave saved;
            try (var world = context.worldBuilder().create()) {
                saved = world.getWorldSave();
                world.getConnection().waitForChunksRender();
                checkFormEdits(context);
                checkMalformedImport(context);
                context.setScreen(() -> null);
                context.runOnClient(client -> preparePacks(client.getSingleplayerServer()));
                world.getServer().runOnServer(server -> server.getPackRepository().reload());
                world.getServer().runCommand("datapack enable \"file/dialog_low\" first");
                world.getServer().waitFor(server -> server.getPackRepository().getSelectedIds().contains("file/dialog_low"));
                world.getServer().runCommand("datapack enable \"file/dialog_high\" last");
                world.getServer().waitFor(server ->
                        server.getWorldData().getDataConfiguration().dataPacks().getEnabled().contains("file/dialog_high"));
            }
            try (var world = saved.open()) {
                world.getConnection().waitForChunksRender();
                context.runOnClient(client -> checkReopenedPack(client.getSingleplayerServer()));
                context.runOnClient(client -> client.getConnection().sendCommand("dialogeditor dialog_test:shared"));
                context.waitForScreen(DialogEditorScreen.class);
                context.clickScreenButton("Save & Show");
                context.waitForScreen(SimpleDialogScreen.class);
            }
        } catch (IOException e) {
            throw new AssertionError("Could not prepare the test data packs", e);
        }
        if (!failures.isEmpty()) throw new AssertionError(String.join("\n", failures));
        System.out.println("Dialog client regression checks passed");
    }

    private void checkFormEdits(ClientGameTestContext context) {
        var model = new DialogModel();
        var body = new BodyElement();
        body.contents = "A line long enough to detect widget truncation during an actual form edit.";
        model.body.add(body);
        checkFormEdit(context, model, body.contents);

        model = new DialogModel();
        var control = new InputControl();
        control.type = "minecraft:single_option";
        control.key = "choice";
        control.options.add(new Option("dialog_test:stone", "Stone: smooth, polished", true));
        model.inputs.add(control);
        checkFormEdit(context, model, "Stone: smooth, polished");

        model = new DialogModel();
        var text = new InputControl();
        text.key = "note";
        text.label = "Multiline note";
        text.multiline = true;
        model.inputs.add(text);
        checkFormEdit(context, model, "Multiline note");

        var resizeModel = new DialogModel();
        resizeModel.body.add(body);
        var screen = context.computeOnClient(client -> new DialogEditorScreen(resizeModel));
        context.setScreen(() -> screen);
        context.clickScreenButton("Edit");
        context.runOnClient(client -> {
            var field = findField(screen, body.contents);
            field.setValue("Value edited before resize");
            screen.resize(screen.width, screen.height);
            expect(findFieldOrNull(screen, "Value edited before resize") != null,
                    "Resizing the editor discarded a pending form edit");
        });
    }

    private void checkFormEdit(ClientGameTestContext context, DialogModel model, String text) {
        var expected = JsonParser.parseString(DialogJsonGenerator.serialize(model, false));
        var screen = context.computeOnClient(client -> new DialogEditorScreen(model));
        context.setScreen(() -> screen);
        context.clickScreenButton("Edit");
        context.runOnClient(client -> {
            var field = findField(screen, text);
            String value = field.getValue();
            field.setValue(value + " ");
            field.setValue(value);
        });
        context.clickScreenButton("Back to Main List");
        expect(expected.equals(JsonParser.parseString(DialogJsonGenerator.serialize(model, false))),
                "Reapplying an edited field changed its contents: " + text);
    }

    private void checkMalformedImport(ClientGameTestContext context) {
        String invalid = "{'type':'minecraft:notice','title':'Bad'}";
        var screen = context.computeOnClient(client -> DialogEditorScreen.fromJson(invalid, "dialog_test", "broken", "dialog_high"));
        context.setScreen(() -> screen);
        context.runOnClient(client -> expect(screen.children().stream()
                .filter(MultiLineEditBox.class::isInstance).map(MultiLineEditBox.class::cast)
                .anyMatch(editor -> editor.getValue().equals(invalid)), "Malformed JSON was silently normalized into a form"));
    }

    private static EditBox findField(DialogEditorScreen screen, String text) {
        return java.util.Objects.requireNonNull(findFieldOrNull(screen, text), "Could not find the editable field");
    }

    private static EditBox findFieldOrNull(DialogEditorScreen screen, String text) {
        return screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
                .filter(widget -> widget.isVisible() && widget.getValue().contains(text)).findFirst().orElse(null);
    }

    private void preparePacks(IntegratedServer server) throws IOException {
        Path root = server.getWorldPath(LevelResource.DATAPACK_DIR);
        Path low = writeDialog(root, "dialog_low", "shared", notice("Low priority, newer file"));
        Path high = writeDialog(root, "dialog_high", "shared", notice("High priority, older file"));
        Files.setLastModifiedTime(low, FileTime.fromMillis(2_000_000));
        Files.setLastModifiedTime(high, FileTime.fromMillis(1_000_000));
        writeDialog(root, "dialog_high", "later", notice("Forward reference target"));

        var saved = DialogDatapackManager.saveToDatapack(server, "dialog_test", "dependent", "dialog_high", DEPENDENT);
        expect(saved.isSuccess() && !saved.isHotSwapped(), "A valid forward reference must save for world reopen");
        String previousDiagnostic = ModGlobalState.lastDatapackErrorDetails;
        var missing = DialogDatapackManager.saveToDatapack(server, "dialog_test", "dependent", "dialog_high",
                DEPENDENT.replace("dialog_test:later", "dialog_test:missing"));
        expect(!missing.isSuccess(), "An undefined reference should fail");
        expect(missing.getErrorMessage() != null && missing.getErrorMessage().contains("dialog_test:missing"),
                "A rejected reference did not identify the unresolved ID");
        expect(DEPENDENT.equals(Files.readString(high.resolveSibling("dependent.json"))),
                "A rejected save changed the previous file");
        expect(java.util.Objects.equals(previousDiagnostic, ModGlobalState.lastDatapackErrorDetails),
                "Local validation replaced the world-loading diagnostic");

        Path invalid = Files.createDirectories(root.resolve("dialog_invalid"));
        Files.writeString(invalid.resolve("pack.mcmeta"), "{\"pack\":}");
        var invalidPack = DialogDatapackManager.saveToDatapack(server, "dialog_test", "broken", "dialog_invalid", notice("Broken pack"));
        expect(!invalidPack.isSuccess(), "A pack with invalid metadata accepted a save");
        expect(!Files.exists(invalid.resolve("data/dialog_test/dialog/broken.json")),
                "A save left a file inside a pack Minecraft will reject");
    }

    private void checkReopenedPack(IntegratedServer server) {
        var registry = server.registryAccess().lookupOrThrow(Registries.DIALOG);
        expect(registry.containsKey(Identifier.parse("dialog_test:dependent")), "The forward reference did not load on world reopen");
        var loaded = DialogDatapackManager.loadDialog(server, "dialog_test:shared");
        expect(loaded.isSuccess() && loaded.getDatapackName().equals("dialog_high")
                && loaded.getJson().contains("High priority"), "Loading a duplicate ID ignored active pack priority");
    }

    private void expect(boolean result, String message) {
        if (!result) failures.add(message);
    }

    private static Path writeDialog(Path root, String pack, String file, String json) throws IOException {
        Path packRoot = root.resolve(pack);
        Path path = packRoot.resolve("data/dialog_test/dialog/" + file + ".json");
        Files.createDirectories(path.getParent());
        Files.writeString(packRoot.resolve("pack.mcmeta"), FORMAT);
        Files.writeString(path, json);
        return path;
    }

    private static String notice(String title) {
        return "{\"type\":\"notice\",\"title\":" + new com.google.gson.JsonPrimitive(title) + "}";
    }
}

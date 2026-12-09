package com.potan.mapmakerutils;

import com.google.gson.JsonParser;
import com.potan.mapmakerutils.util.DialogEditorValidator;
import com.potan.mapmakerutils.util.DialogJsonGenerator;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;

import java.util.List;

public class DialogExportCheck {
    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        String tagList = """
                {"type":"minecraft:dialog_list","title":"Quick Actions","dialogs":"#minecraft:quick_actions"}
                """;
        var model = DialogJsonGenerator.deserialize(tagList);
        assert model.dialogs.equals(List.of("#minecraft:quick_actions"));
        assert JsonParser.parseString(DialogJsonGenerator.serialize(model, true)).equals(JsonParser.parseString(tagList));

        String inlineList = """
                {"type":"minecraft:dialog_list","title":"List","dialogs":{"type":"minecraft:notice","title":"Inline"}}
                """;
        var inline = DialogJsonGenerator.deserialize(inlineList);
        assert inline.dialogs.size() == 1;
        assert DialogEditorValidator.validateForExport(inline, null).isValid();

        var empty = new DialogJsonGenerator.DialogModel();
        empty.type = "minecraft:dialog_list";
        assert DialogEditorValidator.validateForExport(empty, null).isValid();

        String nativeJson = """
                {"type":"notice","title":"Title","body":{"type":"plain_message","contents":["A",{"text":"B","bold":true}]}}
                """;
        assert DialogEditorValidator.validateForExport(nativeJson, null).isValid();
        assert !DialogEditorValidator.validateForExport("{\"type\":\"notice\",\"title\":\"Invalid\",}", null).isValid();
        assert !DialogEditorValidator.validateForExport("{\"type\":\"missing\",\"title\":\"Invalid\"}", null).isValid();

        var form = new DialogJsonGenerator.DialogModel();
        form.title = "{\"text\":}";
        assert !DialogEditorValidator.validateForExport(form, null).isValid();
        form.title = "Payload regression";
        form.noticeAction = new DialogJsonGenerator.ClickAction("Send", "custom");
        form.noticeAction.action.customId = "test:custom";
        for (String payload : List.of("[1,2]", "42", "true", "\"hello\"", "{\"ok\":1}")) {
            form.noticeAction.action.customPayload = payload;
            String json = DialogJsonGenerator.serialize(form, false);
            var value = JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("action")
                    .getAsJsonObject("action").get("payload");
            assert value.equals(JsonParser.parseString(payload)) : value;
            var roundTrip = DialogJsonGenerator.deserialize(json);
            assert roundTrip.noticeAction.action.customPayload.equals(payload);
            assert DialogEditorValidator.validateForExport(form, null).isValid();
        }

        var options = DialogJsonGenerator.parseOptions("""
                ["simple",{"id":"demo:stone","display":{"text":"Stone: smooth, polished"},"initial":true}]
                """);
        assert options.size() == 2;
        var choice = options.get(1);
        assert choice.id.equals("demo:stone") && choice.initial;
        assert DialogJsonGenerator.encodeOptions(options).get(1).getAsJsonObject().getAsJsonObject("display")
                .get("text").getAsString().equals("Stone: smooth, polished");

        var blankLabels = DialogJsonGenerator.encodeOptions(DialogJsonGenerator.parseOptions("""
                ["fallback",{"id":"blank","display":""}]
                """));
        assert !blankLabels.get(0).getAsJsonObject().has("display");
        assert blankLabels.get(1).getAsJsonObject().has("display") : "Explicitly empty labels must survive editing";
        assert blankLabels.get(1).getAsJsonObject().get("display").getAsString().isEmpty();

        var item = new DialogJsonGenerator.BodyElement();
        item.type = "minecraft:item";
        item.itemComponents = "{\"minecraft:custom_name\":}";
        var draft = new DialogJsonGenerator.DialogModel();
        draft.body.add(item);
        assertFails(() -> DialogJsonGenerator.serialize(draft, true),
                "Switching to JSON must not silently remove invalid item components");

        var dynamic = new DialogJsonGenerator.DialogModel();
        dynamic.noticeAction = new DialogJsonGenerator.ClickAction("Send", "dynamic/custom");
        dynamic.noticeAction.action.dynamicCustomId = "test:custom";
        dynamic.noticeAction.action.dynamicAdditions = "[1,2]";
        assertFails(() -> DialogJsonGenerator.serialize(dynamic, true),
                "Switching to JSON must not silently remove invalid additions");

        var incomplete = new DialogJsonGenerator.DialogModel();
        incomplete.noticeAction = new DialogJsonGenerator.ClickAction("Open", "open_url");
        var button = JsonParser.parseString(DialogJsonGenerator.serialize(incomplete, false)).getAsJsonObject()
                .getAsJsonObject("action");
        assert button.has("action") : "Switching to JSON must preserve the selected action even if the URL is incomplete";
        assert !DialogEditorValidator.validateForExport(incomplete, null).isValid();

        assertFails(() -> DialogJsonGenerator.deserialize("{'type':'minecraft:notice','title':'Bad'}"),
                "Import must not silently normalize malformed JSON into a valid form");

        checkVanillaTypes();
        checkDraftValuesSurviveConversion();
    }

    private static void checkDraftValuesSurviveConversion() {
        var draft = new DialogJsonGenerator.DialogModel();
        draft.type = "minecraft:multi_action";
        var body = new DialogJsonGenerator.BodyElement();
        body.type = "minecraft:item";
        body.itemId = "";
        draft.body.add(body);

        var text = new DialogJsonGenerator.InputControl();
        text.key = "message";
        text.initialText = "Fix the limit before exporting this text";
        text.maxLength = 4;
        draft.inputs.add(text);

        var range = new DialogJsonGenerator.InputControl();
        range.type = "minecraft:number_range";
        range.key = "volume";
        range.step = 0f;
        range.initialFloat = 999f;
        draft.inputs.add(range);

        var json = JsonParser.parseString(DialogJsonGenerator.serialize(draft, true)).getAsJsonObject();
        assert json.getAsJsonArray("actions").isEmpty() : "A draft must not acquire a button it did not have";
        assert json.getAsJsonArray("body").get(0).getAsJsonObject().getAsJsonObject("item")
                .get("id").getAsString().isEmpty() : "A draft must not acquire an item it did not have";
        var inputs = json.getAsJsonArray("inputs");
        assert inputs.get(0).getAsJsonObject().get("initial").getAsString().equals(text.initialText)
                : "Switching to JSON must not truncate a draft input";
        var numeric = inputs.get(1).getAsJsonObject();
        assert numeric.get("step").getAsFloat() == 0f && numeric.get("initial").getAsFloat() == 999f
                : "Switching to JSON must preserve entered numeric parameters";
        assert !DialogEditorValidator.validateForExport(draft, null).isValid();
    }

    private static void checkVanillaTypes() {
        for (String type : List.of("notice", "confirmation", "multi_action", "server_links", "dialog_list")) {
            var model = new DialogJsonGenerator.DialogModel();
            model.type = "minecraft:" + type;
            model.actions.add(new DialogJsonGenerator.ClickAction("Close", "close"));
            model.dialogs.add("{\"type\":\"minecraft:notice\",\"title\":\"Nested\"}");
            for (String inputType : List.of("text", "boolean", "single_option", "number_range")) {
                var input = new DialogJsonGenerator.InputControl();
                input.type = "minecraft:" + inputType;
                input.key = inputType;
                input.options.add(new DialogJsonGenerator.Option("blank", "", true));
                model.inputs.add(input);
            }
            var validation = DialogEditorValidator.validateForExport(model, null);
            assert validation.isValid() : type + " " + validation.getMessage();
            String json = DialogJsonGenerator.serialize(model, true);
            var roundTrip = DialogJsonGenerator.serialize(DialogJsonGenerator.deserialize(json), false);
            assert JsonParser.parseString(json).equals(JsonParser.parseString(roundTrip)) : type;
        }
    }

    private static void assertFails(Runnable operation, String message) {
        try {
            operation.run();
        } catch (IllegalArgumentException | com.google.gson.JsonParseException e) {
            return;
        }
        throw new AssertionError(message);
    }
}

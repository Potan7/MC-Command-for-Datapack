package com.potan.mapmakerutils.util;

import com.google.gson.JsonElement;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;
import com.mojang.serialization.JsonOps;
import com.potan.mapmakerutils.util.DialogJsonGenerator.*;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.dialog.Dialog;

import java.net.URI;
import java.util.HashSet;
import java.util.Set;

public class DialogEditorValidator {
    private static final Gson STRICT_JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    public static class ValidationResult {
        private final boolean valid;
        private final String message;

        public ValidationResult(boolean valid, String message) {
            this.valid = valid;
            this.message = message;
        }

        public boolean isValid() {
            return valid;
        }

        public String getMessage() {
            return message;
        }

        public static ValidationResult success() {
            return new ValidationResult(true, "");
        }

        public static ValidationResult error(String message) {
            return new ValidationResult(false, message);
        }
    }

    public static ValidationResult validateForExport(DialogModel model, RegistryAccess registryAccess) {
        var result = validateForm(model);
        if (!result.isValid()) return result;
        try {
            return validateForExport(DialogJsonGenerator.serialize(model, false), registryAccess);
        } catch (RuntimeException e) {
            return ValidationResult.error(e.getMessage());
        }
    }

    public static ValidationResult validateForm(DialogModel model) {
        try {
            return validateFormFields(model);
        } catch (RuntimeException e) {
            return ValidationResult.error(e.getMessage());
        }
    }

    private static ValidationResult validateFormFields(DialogModel model) {
        if (model.type.equals("minecraft:multi_action") && model.actions.isEmpty()) {
            return ValidationResult.error("Multi-action dialogs require at least one action.");
        }

        Set<String> keys = new HashSet<>();
        for (int i = 0; i < model.inputs.size(); i++) {
            InputControl input = model.inputs.get(i);
            String key = input.key == null ? "" : input.key;
            if (!key.matches("^[A-Za-z0-9_]+$")) {
                return ValidationResult.error("Input #" + (i + 1) + " key must contain only letters, numbers, and underscores.");
            }
            if (!keys.add(key)) {
                return ValidationResult.error("Input key '" + key + "' is duplicated.");
            }
            if (input.type.equals("minecraft:single_option")) {
                if (input.options.isEmpty()) {
                    return ValidationResult.error("Single-option input #" + (i + 1) + " requires at least one option.");
                }
                long initialCount = input.options.stream().filter(option -> option.initial).count();
                if (initialCount > 1) {
                    return ValidationResult.error("Single-option input #" + (i + 1) + " has multiple initial options.");
                }
                for (Option option : input.options) {
                    if (option.id == null || option.id.isEmpty()) {
                        return ValidationResult.error("Single-option input #" + (i + 1) + " contains an empty option ID.");
                    }
                }
            }
            if (input.type.equals("minecraft:number_range")) {
                if (input.step != null && input.step <= 0) {
                    return ValidationResult.error("Number-range input #" + (i + 1) + " step must be greater than 0.");
                }
                if (input.initialFloat != null
                        && (input.initialFloat < Math.min(input.start, input.end)
                        || input.initialFloat > Math.max(input.start, input.end))) {
                    return ValidationResult.error("Number-range input #" + (i + 1) + " initial value is outside its range.");
                }
            }
            if (input.type.equals("minecraft:text") && input.initialText.length() > input.maxLength) {
                return ValidationResult.error("Text input #" + (i + 1) + " initial value exceeds its maximum length.");
            }
        }

        if (model.type.equals("minecraft:dialog_list")) {
            for (String dialog : model.dialogs) {
                if (model.dialogs.size() == 1 && isDialogTag(dialog)) {
                    continue;
                }
                if (!isValidIdentifier(dialog) && !isJsonObject(dialog)) {
                    return ValidationResult.error("Use a single #dialog tag, or a list of dialog IDs and inline dialogs.");
                }
            }
        }

        for (int i = 0; i < model.body.size(); i++) {
            BodyElement body = model.body.get(i);
            if (body.type.equals("minecraft:item")) {
                if (!isValidIdentifier(body.itemId) || body.itemId.equals("minecraft:air")) {
                    return ValidationResult.error("Item body #" + (i + 1) + " has an invalid or empty item ID.");
                }
                if (!isJsonObjectOrEmpty(body.itemComponents)) {
                    return ValidationResult.error("Item body #" + (i + 1) + " components must be a JSON object.");
                }
            }
        }

        ValidationResult actionResult;
        switch (model.type) {
            case "minecraft:notice":
                actionResult = validateAction(model.noticeAction);
                if (!actionResult.isValid()) return actionResult;
                break;
            case "minecraft:confirmation":
                actionResult = validateAction(model.confirmYes);
                if (!actionResult.isValid()) return actionResult;
                actionResult = validateAction(model.confirmNo);
                if (!actionResult.isValid()) return actionResult;
                break;
            case "minecraft:multi_action":
                actionResult = validateAction(model.exitAction);
                if (!actionResult.isValid()) return actionResult;
                for (ClickAction action : model.actions) {
                    actionResult = validateAction(action);
                    if (!actionResult.isValid()) return actionResult;
                }
                break;
            case "minecraft:server_links", "minecraft:dialog_list":
                actionResult = validateAction(model.exitAction);
                if (!actionResult.isValid()) return actionResult;
                break;
        }

        return ValidationResult.success();
    }

    public static ValidationResult validateForExport(String json, RegistryAccess registryAccess) {
        try {
            decodeDialog(json, registryAccess);
            return ValidationResult.success();
        } catch (RuntimeException e) {
            return ValidationResult.error("Minecraft rejected this dialog: " + e.getMessage());
        }
    }

    static Dialog decodeDialog(String json, RegistryAccess registryAccess) {
        JsonElement document = parseDialogJson(json);
        var ops = registryAccess == null ? JsonOps.INSTANCE : RegistryOps.create(JsonOps.INSTANCE, registryAccess);
        return Dialog.DIRECT_CODEC.parse(ops, document).getOrThrow();
    }

    static JsonElement parseDialogJson(String json) {
        JsonElement document = parseJson(json);
        if (!document.isJsonObject()) throw new IllegalArgumentException("A dialog must be a JSON object.");
        return document;
    }

    static JsonElement parseJson(String json) {
        JsonElement document = STRICT_JSON.fromJson(json, JsonElement.class);
        if (document == null) throw new IllegalArgumentException("JSON is empty.");
        return document;
    }

    public static ValidationResult validateAction(ClickAction action) {
        if (action == null || action.action == null) return ValidationResult.success();
        String type = cleanType(action.action.type);
        switch (type) {
            case "", "close":
                return ValidationResult.success();
            case "none", "wait_for_response":
                return ValidationResult.error("'" + type + "' can only be used as an after action.");
            case "open_url":
                if (!isValidUrl(action.action.url)) {
                    return ValidationResult.error("Open URL action contains an invalid URL.");
                }
                return ValidationResult.success();
            case "show_dialog":
                if (!isValidIdentifier(action.action.showDialogId) && !isJsonObject(action.action.showDialogId)) {
                    return ValidationResult.error("Show-dialog action requires a valid dialog ID or inline dialog object.");
                }
                return ValidationResult.success();
            case "custom":
                if (!isValidIdentifier(action.action.customId) || !isJsonValueOrEmpty(action.action.customPayload)) {
                    return ValidationResult.error("Custom action contains an invalid ID or payload.");
                }
                return ValidationResult.success();
            case "dynamic/custom":
                if (!isValidIdentifier(action.action.dynamicCustomId) || !isJsonObjectOrEmpty(action.action.dynamicAdditions)) {
                    return ValidationResult.error("Dynamic custom action contains an invalid ID or additions object.");
                }
                return ValidationResult.success();
            case "run_command", "suggest_command", "change_page", "copy_to_clipboard", "dynamic/run_command":
                return ValidationResult.success();
            default:
                return ValidationResult.error("Unknown button action type: " + action.action.type);
        }
    }

    public static String cleanType(String type) {
        if (type == null) return "";
        int separator = type.indexOf(':');
        return separator >= 0 ? type.substring(separator + 1) : type;
    }

    public static boolean isValidIdentifier(String value) {
        return value != null && value.matches("^(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+$");
    }

    public static boolean isDialogTag(String value) {
        return value != null && value.startsWith("#") && isValidIdentifier(value.substring(1));
    }

    public static boolean isValidUrl(String value) {
        if (value == null || value.isBlank()) return false;
        try {
            return URI.create(value).isAbsolute();
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isJsonObjectOrEmpty(String value) {
        if (value == null || value.isBlank()) return true;
        return isJsonObject(value);
    }

    public static boolean isJsonObject(String value) {
        if (value == null || value.isBlank()) return false;
        try {
            return parseJson(value).isJsonObject();
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isJsonValueOrEmpty(String value) {
        if (value == null || value.isBlank()) return true;
        try {
            parseJson(value);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}

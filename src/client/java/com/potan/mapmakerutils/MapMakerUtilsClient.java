package com.potan.mapmakerutils;

import java.io.File;
import java.nio.file.Path;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import com.mojang.blaze3d.Blaze3D;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.potan.mapmakerutils.screen.DialogEditorScreen;
import com.potan.mapmakerutils.util.DialogDatapackManager;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.resources.Identifier;

public class MapMakerUtilsClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		// Register client-side commands
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			dispatcher.register(LiteralArgumentBuilder.<FabricClientCommandSource>literal("openpackfolder").executes(this::openDatapackFolder));
		});

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			dispatcher.register(LiteralArgumentBuilder.<FabricClientCommandSource>literal("hardreload").executes(this::hardReload));
		});

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			dispatcher.register(LiteralArgumentBuilder.<FabricClientCommandSource>literal("copypos")
				.executes(this::copyPos)
				.then(LiteralArgumentBuilder.<FabricClientCommandSource>literal("me").executes(this::copyPos))
				.then(LiteralArgumentBuilder.<FabricClientCommandSource>literal("lookat").executes(this::copyLookAtPos)));
		});

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			dispatcher.register(LiteralArgumentBuilder.<FabricClientCommandSource>literal("copyrot").executes(this::copyRot));
		});

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			dispatcher.register(LiteralArgumentBuilder.<FabricClientCommandSource>literal("openvscode").executes(this::openWithVSCode));
		});

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			dispatcher.register(LiteralArgumentBuilder.<FabricClientCommandSource>literal("dialogeditor")
				.executes(this::openEditorEmpty)
				.then(RequiredArgumentBuilder.<FabricClientCommandSource, String>argument("dialogId", StringArgument.greedyString())
					.suggests((context, builder) -> {
						String remaining = builder.getRemaining().toLowerCase();
						for (String id : DialogDatapackManager.scanExistingDialogs(Minecraft.getInstance().getSingleplayerServer())) {
							if (id.toLowerCase().startsWith(remaining)) {
								builder.suggest(id);
							}
						}
						return builder.buildFuture();
					})
					.executes(this::openEditorExisting)));
		});

	}

	int openEditorEmpty(CommandContext<FabricClientCommandSource> context) {
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> {
			mc.setScreenAndShow(new DialogEditorScreen(null));
		});
		return Command.SINGLE_SUCCESS;
	}

	int openEditorExisting(CommandContext<FabricClientCommandSource> context) {
		Minecraft mc = Minecraft.getInstance();
		String dialogIdStr = StringArgument.getString(context, "dialogId");

		Identifier dialogId;
		try {
			dialogId = Identifier.parse(dialogIdStr);
		} catch (Exception e) {
			context.getSource().sendError(Component.literal("§cInvalid dialog ID format. Must be namespace:id"));
			return 0;
		}

		IntegratedServer server = mc.getSingleplayerServer();
		if (server == null) {
			context.getSource().sendError(Component.translatable("mapmakerutils.error.singleplayer_only"));
			return 0;
		}

		var loaded = DialogDatapackManager.loadDialog(server, dialogId.toString());
		if (!loaded.isSuccess()) {
			context.getSource().sendError(Component.literal("Error reading dialog: " + loaded.getErrorMessage()));
			return 0;
		}

		mc.execute(() -> mc.setScreenAndShow(DialogEditorScreen.fromJson(
				loaded.getJson(), loaded.getNamespace(), loaded.getFilename(), loaded.getDatapackName())));

		return Command.SINGLE_SUCCESS;
	}

	int openWithVSCode(CommandContext<FabricClientCommandSource> context) {
		Minecraft mc = Minecraft.getInstance();
		IntegratedServer server = mc.getSingleplayerServer();

		if (server != null) {
			try {
				Path datapckPath = server.getWorldPath(LevelResource.DATAPACK_DIR).toAbsolutePath().normalize();
				
				// Security check: Verify that the path is strictly inside the game's saves directory
				Path savesDir = mc.gameDirectory.toPath().resolve("saves").toAbsolutePath().normalize();
				if (!datapckPath.startsWith(savesDir)) {
					context.getSource().sendError(Component.literal("§cSecurity Error: Datapack directory is outside the game's saves folder!"));
					return 0;
				}

				File file = datapckPath.toFile();
				if (!file.exists()) file.mkdirs();

				String path = file.getAbsolutePath();
				
				// Execute VS Code directly without 'cmd.exe /c' wrapper to prevent shell command injection
				ProcessBuilder pb = new ProcessBuilder("code", path);
				pb.start();
				context.getSource().sendFeedback(Component.translatable("mapmakerutils.feedback.vscode_opening"));
			} catch (Exception e) {
				context.getSource().sendError(Component.translatable("mapmakerutils.error.vscode_failed"));
				return 0;
			}
		} else {
			context.getSource().sendError(Component.translatable("mapmakerutils.error.singleplayer_only"));
			return 0;
		}
		return Command.SINGLE_SUCCESS;
	}

	int openDatapackFolder(CommandContext<FabricClientCommandSource> context) {
		Minecraft mc = Minecraft.getInstance();
		IntegratedServer server = mc.getSingleplayerServer();

		if (server != null) {
			try {
				Path datapckPath = server.getWorldPath(LevelResource.DATAPACK_DIR);
				File file = datapckPath.toFile();
				if (file.exists()) {
					Blaze3D.openPath(datapckPath);
					context.getSource().sendFeedback(Component.translatable("mapmakerutils.feedback.datapack_folder_opened"));
				}
				else {
					file.mkdirs();
					Blaze3D.openPath(datapckPath);
					context.getSource().sendFeedback(Component.translatable("mapmakerutils.feedback.datapack_folder_created"));
				}
					
			} catch (Exception e) {
				context.getSource().sendError(Component.translatable("mapmakerutils.feedback.failed_to_open_datapack", e.getMessage()));
				return 0;
			}
		} else {
			context.getSource().sendError(Component.translatable("mapmakerutils.error.singleplayer_only"));
			return 0;
		}
		return Command.SINGLE_SUCCESS;
	}

	int hardReload(CommandContext<FabricClientCommandSource> context) {
		Minecraft mc = Minecraft.getInstance();
		IntegratedServer server = mc.getSingleplayerServer();

		if (server != null) {
			ModGlobalState.WorldToRejoin = server.getWorldPath(LevelResource.ROOT).getParent().getFileName().toString();
			mc.disconnectFromWorld(Component.literal("Reload Map"));
			context.getSource().sendFeedback(Component.translatable("mapmakerutils.feedback.reloading_world"));
		} else {
			context.getSource().sendError(Component.translatable("mapmakerutils.error.singleplayer_only"));
			return 0;
		}

		return Command.SINGLE_SUCCESS;
	}

	int copyPos(CommandContext<FabricClientCommandSource> context) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player != null) {
			BlockPos pos = mc.player.blockPosition();
			String posString = pos.getX() + " " + pos.getY() + " " + pos.getZ();
			mc.keyboardHandler.setClipboard(posString);
			context.getSource().sendFeedback(Component.translatable("mapmakerutils.feedback.position_copied", posString));
			return Command.SINGLE_SUCCESS;
		}
		return 0;
	}

	int copyLookAtPos(CommandContext<FabricClientCommandSource> context) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.hitResult != null && mc.hitResult.getType() == HitResult.Type.BLOCK) {
			BlockHitResult blockHit = (BlockHitResult) mc.hitResult;
			BlockPos pos = blockHit.getBlockPos();
			String posString = pos.getX() + " " + pos.getY() + " " + pos.getZ();

			mc.keyboardHandler.setClipboard(posString);
			context.getSource().sendFeedback(Component.translatable("mapmakerutils.feedback.lookat_position_copied", posString));
			return Command.SINGLE_SUCCESS;
		} else {
			context.getSource().sendError(Component.translatable("mapmakerutils.error.no_block_looked_at"));
			return 0;
		}
	}

	int copyRot(CommandContext<FabricClientCommandSource> context) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player != null) {
			float yaw = mc.player.getYRot();
			float pitch = mc.player.getXRot();
			String rotString = yaw + " " + pitch;
			mc.keyboardHandler.setClipboard(rotString);
			context.getSource().sendFeedback(Component.translatable("mapmakerutils.feedback.rotation_copied", rotString));
			return Command.SINGLE_SUCCESS;
		}
		return 0;
	}
}

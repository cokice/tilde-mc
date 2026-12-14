package io.github.cokice.tilde.service;

import io.github.cokice.tilde.Json;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Reconstruct the crosshair from the server's current camera and reach, without trusting client coordinates. */
public final class LookTarget {
	private LookTarget() {
	}

	public static String describe(final ServerPlayer player) {
		Entity camera = player.getCamera();
		Vec3 eye = camera.getEyePosition();
		HitResult hit = pick(player, camera, eye);
		if (hit == null || hit.getType() == HitResult.Type.MISS) {
			return "未命中";
		}
		String distance = "，距离 " + Json.round(eye.distanceTo(hit.getLocation())) + " 格";
		if (hit instanceof EntityHitResult target) {
			Entity entity = target.getEntity();
			return "实体 " + BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()) + "，UUID " + entity.getStringUUID()
				+ "，所在方块 " + entity.blockPosition().toShortString() + distance;
		}
		BlockHitResult block = (BlockHitResult) hit;
		var pos = block.getBlockPos();
		return "方块 " + BuiltInRegistries.BLOCK.getKey(camera.level().getBlockState(pos).getBlock())
			+ "，坐标 " + pos.toShortString() + "，命中面 " + block.getDirection().getSerializedName() + distance;
	}

	private static @Nullable HitResult pick(final ServerPlayer player, final Entity camera, final Vec3 eye) {
		double blocks = player.blockInteractionRange();
		double entities = player.entityInteractionRange();
		var range = player.getActiveItem().get(DataComponents.ATTACK_RANGE);
		if (range != null) {
			HitResult hit = range.getClosesetHit(camera, 1.0F, EntitySelector.CAN_BE_PICKED);
			if (hit instanceof EntityHitResult || (hit.getType() == HitResult.Type.BLOCK && hit.getLocation().closerThan(eye, blocks))) {
				return hit;
			}
		}

		HitResult block = camera.pick(Math.max(blocks, entities), 1.0F, false);
		Vec3 end = block.getLocation();
		var box = camera.getBoundingBox().expandTowards(end.subtract(eye)).inflate(1.0);
		EntityHitResult target = ProjectileUtil.getEntityHitResult(camera, eye, end, box, EntitySelector.CAN_BE_PICKED, eye.distanceToSqr(end));
		if (target != null && eye.distanceToSqr(target.getLocation()) < eye.distanceToSqr(end)) {
			return target.getLocation().closerThan(eye, entities) ? target : null;
		}
		return end.closerThan(eye, blocks) ? block : null;
	}
}

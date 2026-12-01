package dev.mcpfabric.handlers.support;

import dev.mcpfabric.bridge.RpcException;

/**
 * Shared bounds for vision, entity, and world observation/fill queries (#7).
 */
public final class VisionLimits {
	public static final int FIND_BLOCKS_MIN_RADIUS = 1;
	public static final int FIND_BLOCKS_MAX_RADIUS = 128;
	public static final int FIND_BLOCKS_MIN_RESULTS = 1;
	public static final int FIND_BLOCKS_MAX_RESULTS = 1024;
	public static final int MAX_FILTER_IDS = 256;

	public static final double RAYCAST_MIN_DISTANCE = 0.1;
	public static final double RAYCAST_MAX_DISTANCE = 256.0;

	public static final long MAX_FILL_VOLUME = 32_768L;

	public static final double ENTITIES_MIN_RADIUS = 1.0;
	public static final double ENTITIES_MAX_RADIUS = 256.0;
	public static final int ENTITIES_MIN_RESULTS = 1;
	public static final int ENTITIES_MAX_RESULTS = 1000;

	public static final double SCENE_MIN_DISTANCE = 1.0;
	public static final double SCENE_MAX_DISTANCE = 128.0;
	public static final int SCENE_MIN_RAYS = 1;
	public static final int SCENE_MAX_RAYS = 33;

	private VisionLimits() {}

	public static int findBlocksRadius(int radius) throws RpcException {
		return intRange(radius, FIND_BLOCKS_MIN_RADIUS, FIND_BLOCKS_MAX_RADIUS, "radius");
	}

	public static int findBlocksMaxResults(int maxResults) throws RpcException {
		return intRange(maxResults, FIND_BLOCKS_MIN_RESULTS, FIND_BLOCKS_MAX_RESULTS, "maxResults");
	}

	public static double raycastMaxDistance(double maxDistance) throws RpcException {
		return doubleRange(maxDistance, RAYCAST_MIN_DISTANCE, RAYCAST_MAX_DISTANCE, "maxDistance");
	}

	public static double entitiesRadius(double radius) throws RpcException {
		return doubleRange(radius, ENTITIES_MIN_RADIUS, ENTITIES_MAX_RADIUS, "radius");
	}

	public static int entitiesMaxResults(int maxResults) throws RpcException {
		return intRange(maxResults, ENTITIES_MIN_RESULTS, ENTITIES_MAX_RESULTS, "maxResults");
	}

	public static double sceneMaxDistance(double maxDistance) throws RpcException {
		return doubleRange(maxDistance, SCENE_MIN_DISTANCE, SCENE_MAX_DISTANCE, "maxDistance");
	}

	public static int sceneRayColumns(int cols) throws RpcException {
		return intRange(cols, SCENE_MIN_RAYS, SCENE_MAX_RAYS, "rayColumns");
	}

	public static int sceneRayRows(int rows) throws RpcException {
		return intRange(rows, SCENE_MIN_RAYS, SCENE_MAX_RAYS, "rayRows");
	}

	public static int filterCount(int size, String fieldName) throws RpcException {
		if (size > MAX_FILTER_IDS) {
			throw RpcException.badRequest("Param '" + fieldName + "' takes at most " + MAX_FILTER_IDS + " entries.");
		}
		return size;
	}

	private static int intRange(int value, int min, int max, String fieldName) throws RpcException {
		if (value < min || value > max) {
			throw RpcException.badRequest("Param '" + fieldName + "' must be between " + min + " and " + max + ".");
		}
		return value;
	}

	private static double doubleRange(double value, double min, double max, String fieldName) throws RpcException {
		if (!Double.isFinite(value) || value < min || value > max) {
			throw RpcException.badRequest("Param '" + fieldName + "' must be between " + min + " and " + max + ".");
		}
		return value;
	}
}

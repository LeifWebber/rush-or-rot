package dev.rushorrot.core.lobby.plan;

/**
 * The stand-in facility placed when a pack lacks a required function: beside the central landing a lectern, a written
 * sign, a model point or a vault block; beside the vaults an ender chest for the locker ({@link FallbackSites#lockers});
 * beside the altar landing a model point for the trader ({@link FallbackSites#trader}).
 */
public enum Fallback { NONE, LECTERN, SIGN, MODEL, VAULT, ENDER_CHEST, ALTAR_MODEL }

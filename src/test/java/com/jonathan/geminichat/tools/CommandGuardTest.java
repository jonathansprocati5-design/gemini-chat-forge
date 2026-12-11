package com.jonathan.geminichat.tools;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CommandGuardTest {

    private static final List<String> BLOCKED = List.of("stop", "op", "deop", "ban");

    @Test
    void allowsNormalCommands() {
        CommandGuard.ValidationResult res = CommandGuard.validate("/time set day", BLOCKED);
        assertTrue(res.allowed());
        assertEquals("time set day", res.normalizedCommand());
    }

    @Test
    void blocksDirectAndNamespacedBlockedCommands() {
        assertFalse(CommandGuard.validate("stop", BLOCKED).allowed());
        assertFalse(CommandGuard.validate("/minecraft:stop", BLOCKED).allowed());
        assertFalse(CommandGuard.validate("OP Steve", BLOCKED).allowed());
    }

    @Test
    void blocksExecuteRunBypassAttempts() {
        assertFalse(CommandGuard.validate("execute as @a run stop", BLOCKED).allowed());
        assertFalse(CommandGuard.validate("execute run minecraft:ban Griefer", BLOCKED).allowed());
        assertTrue(CommandGuard.validate("execute as @a run weather clear", BLOCKED).allowed());
    }

    @Test
    void blocksEmptyOrMultilineCommands() {
        assertFalse(CommandGuard.validate("   ", BLOCKED).allowed());
        assertFalse(CommandGuard.validate("time set day\nstop", BLOCKED).allowed());
    }
}

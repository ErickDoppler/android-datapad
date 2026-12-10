package com.example.datapad.ui

import com.example.datapad.desk.Presets
import com.example.datapad.tool.ToolRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

class HelpTextTest {
    @Test fun everyToolIsDescribed() {
        val missing = ToolRegistry.types.filter { !HelpText.hasTool(it.id) }.map { it.id }
        assertTrue("no help text for $missing", missing.isEmpty())
    }

    @Test fun noDescriptionForAToolThatDoesNotExist() {
        val ids = ToolRegistry.types.map { it.id }.toSet()
        val extra = ids.filter { !HelpText.hasTool(it) }
        assertTrue(extra.isEmpty())
    }

    @Test fun everyDesktopNamesRealTools() {
        for (p in Presets.all) for (id in Presets.toolsOf(p)) assertTrue("${p.id}: $id", ToolRegistry.byId(id) != null)
    }
}

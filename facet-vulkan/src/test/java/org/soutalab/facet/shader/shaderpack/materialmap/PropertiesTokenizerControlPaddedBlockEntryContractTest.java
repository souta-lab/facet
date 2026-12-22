package org.soutalab.facet.shader.shaderpack.materialmap;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * {@code parseBlockIdentifier} trimmed the base entry and the NBT
 * name/value with {@code String.trim}, which removes every control at
 * or below space, so a control-padded block entry landed as canonical
 * even though properties whitespace is ASCII. An em-space pad already
 * stayed in the id/name. Only ASCII whitespace is trimmed now.
 */
class PropertiesTokenizerControlPaddedBlockEntryContractTest {

	private static PropertiesTokenizer.ParsedBlockIdentifier parse(String entry) {
		return PropertiesTokenizer.parseBlockIdentifier(entry);
	}

	@Test
	void controlPaddedBaseEntryDoesNotLandAsCanonical() {
		assertNotEquals("minecraft", parse("\u001Cminecraft:stone").id().getNamespace());
		assertNotEquals("stone", parse("minecraft:stone\u001D").id().getName());
		assertNotEquals("stone", parse("\u0001stone").id().getName());
	}

	@Test
	void controlPaddedNbtNameAndValueDoNotLandAsCanonical() {
		var parsed = parse("minecraft:stick[\u001Cnbt.x=\u001D1]");
		assertEquals(1, parsed.nbtProperties().size());
		assertNotEquals("1", parsed.nbtProperties().values().iterator().next().value());
		assertEquals(false, parsed.nbtProperties().containsKey("nbt.x"));
	}

	@Test
	void canonicalAsciiPaddedFormsAreUnchanged() {
		assertEquals("stone", parse(" minecraft:stone ").id().getName());
		assertEquals("stone", parse("\tminecraft:stone\r\n").id().getName());
		assertEquals("stone", parse("\u000Bminecraft:stone\f").id().getName());
		var parsed = parse("minecraft:stick[ nbt.x = 1 ]");
		assertEquals("1", parsed.nbtProperties().get("nbt.x").value());
		// An em-space pad already stayed in the id and still does.
		assertNotEquals("minecraft", parse("\u2003minecraft:stone").id().getNamespace());
	}
}

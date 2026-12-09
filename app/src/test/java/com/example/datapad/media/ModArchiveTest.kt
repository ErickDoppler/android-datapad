package com.example.datapad.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModArchiveTest {

    /** Three items cut from the live feed: an artist's MOD, a member's IT and an MO3, which the player cannot mix. */
    private val feed = """
<rss><channel><item>
	<title><![CDATA[ 04 Dec: LTDM - pueblo (chip) (MOD)]]></title>
	<link>https://api.modarchive.org/downloads.php?moduleid=215951#pueblo.mod</link>
	<description><![CDATA[
			<b><a href="https://api.modarchive.org/downloads.php?moduleid=215951#pueblo.mod" title="pueblo.mod">Download</a> (27.08KB)</b><br />
                <b>Filename:</b> pueblo.mod<br />
		<b>Title:</b>: pueblo (chip)<br />
                <b>Format:</b> MOD<br />
		<b>Uploaded by:</b> Artist <a class='standard-link' href='/member.php?98392' title='LTDM'>LTDM</a>
	]]></description>
</item><item>
	<title><![CDATA[ 04 Dec:  Illuminati Ending (IT)]]></title>
	<link>https://api.modarchive.org/downloads.php?moduleid=215950#endgame3_music.it</link>
	<description><![CDATA[
			<b><a href="https://api.modarchive.org/downloads.php?moduleid=215950#endgame3_music.it" title="endgame3_music.it">Download</a> (1.86MB)</b><br />
                <b>Filename:</b> endgame3_music.it<br />
		<b>Title:</b>: Illuminati Ending<br />
                <b>Format:</b> IT<br />
		<b>Uploaded by:</b> A Member
	]]></description>
</item><item>
	<title><![CDATA[ 01 Dec:  Undeground 1 (MO3)]]></title>
	<link>https://api.modarchive.org/downloads.php?moduleid=215902#chroma_ways_-_undeground_1.mo3</link>
	<description><![CDATA[
			<b><a href="https://api.modarchive.org/downloads.php?moduleid=215902#chroma_ways_-_undeground_1.mo3" title="chroma_ways_-_undeground_1.mo3">Download</a> (50.53KB)</b><br />
                <b>Filename:</b> chroma_ways_-_undeground_1.mo3<br />
		<b>Title:</b>: Undeground 1<br />
                <b>Format:</b> MO3<br />
		<b>Uploaded by:</b> A Member
	]]></description>
</item></channel></rss>"""

    @Test
    fun theFeedBecomesEntries() {
        val list = ModArchive.parse(feed)
        assertEquals(2, list.size)
        val a = list[0]
        assertEquals(215951L, a.id)
        assertEquals("pueblo.mod", a.filename)
        assertEquals("pueblo (chip)", a.title)
        assertEquals("LTDM", a.artist)
        assertEquals("MOD", a.format)
        assertEquals("27.08KB", a.size)
        val b = list[1]
        assertEquals("Illuminati Ending", b.title)
        assertEquals("", b.artist)
        assertEquals("IT", b.format)
        assertEquals("1.86MB", b.size)
    }

    @Test
    fun formatsThePlayerCannotMixAreLeftOut() {
        assertTrue(ModArchive.parse(feed).none { it.format == "MO3" })
    }

    @Test
    fun saveNamesKeepTwoSongsCalledSongApart() {
        val one = ModArchive.Entry(1, "song.mod", "Song", "", "MOD", "")
        val two = ModArchive.Entry(2, "song.mod", "Song", "", "MOD", "")
        assertEquals("song (1).mod", ModArchive.localName(one))
        assertEquals("song (2).mod", ModArchive.localName(two))
    }

    @Test
    fun aHostileFileNameCannotLeaveTheFolder() {
        assertEquals("passwd", ModArchive.clean("../../etc/passwd"))
        assertEquals("evil.mod", ModArchive.clean("..\\..\\evil.mod"))
        assertEquals("module", ModArchive.clean("..."))
        assertFalse(ModArchive.clean("a:b*c?.xm").any { it in ":*?" })
    }

    @Test
    fun entitiesInTitlesAreDecoded() {
        val xml = feed.replace("pueblo (chip)<br", "R&amp;B &#039;98<br")
        assertEquals("R&B '98", ModArchive.parse(xml)[0].title)
    }

    @Test
    fun junkGivesNothing() {
        assertTrue(ModArchive.parse("").isEmpty())
        assertTrue(ModArchive.parse("<html>blocked</html>").isEmpty())
        assertTrue(ModArchive.parse("<item>no link here</item>").isEmpty())
    }
}

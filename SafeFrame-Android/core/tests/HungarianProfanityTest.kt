package com.childsafety.engine

import com.childsafety.engine.text.HungarianProfanity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.6.2: the keyboard's plain-swearing check ([HungarianProfanity]). Every hit below must be found
 * and every innocent word or sentence must pass; the innocent list matters as much as the hits.
 */
class HungarianProfanityTest {

    private val hits = listOf(
        // plain, with and without accents
        "kurva", "kúrva", "KURVA", "Kurva jó", "ez kurvára fáj", "kurvák", "kurvaanyád", "kurva anyád",
        "geci", "gecik", "te geci", "geciláda", "gecis", "lógeci",
        "fasz", "fász", "faszom", "faszomat", "a faszomba", "faszfej", "fàszfej", "faszkalap", "lófasz",
        "lofasz", "balfasz", "agyfasz", "faszság", "faszsag", "faszt", "faszok", "fasza", "faszi",
        "faszkodik", "faszolsz", "fasszopó", "faszszopo",
        "baszd meg", "bazd meg", "bazdmeg", "baszdmeg", "bazmeg", "basszátok meg", "bassza meg",
        "baszki", "kibaszott", "elbaszta", "megbaszlak", "baszás", "baszódj meg",
        "bmeg", "bzmeg",
        "szar", "Ez szar!", "szar az egész", "szaros", "szarul vagyok", "leszarom", "leszarta",
        "beszartam", "kutyaszar", "lószar", "szarházi", "szarrágó", "szarság", "szarra", "szarnak",
        "picsa", "picsába", "a picsába", "picsán", "pina", "pinája", "segg", "seggfej", "segfej",
        "seggem", "nagyseggű", "seggarc", "pöcs", "pöcsfej", "pocsfej", "köcsög", "kocsog", "köcsögök",
        "ribanc", "ribancok", "buzi", "buzik", "szopd le", "szopd ki", "leszopom",
        // stretched, mixed case
        "kuuurvaaa", "KURRVA", "gecciii", "faaaasz", "szaaar", "baaaszd meg",
        // spaced, dotted, split
        "k u r v a", "f.a.s.z", "g-e-c-i", "s z a r", "ku rva", "kur-va", "fa.szom", "ba szd meg",
        "k.u.r.v.a", "f a s z f e j",
        // digits, symbols, hidden letters
        "g3ci", "f4sz", "f@sz", "ba\$zd meg", "k0csog", "5zar", "sz4r", "kurv@",
        "k*rva", "f*sz", "sz*r", "g*ci", "b*szd meg", "k**va", "*kurva*", "sz#r",
        // q / w spellings, look-alike letters
        "qrva", "kurwa", "qurva", "kurvа",
        // zero-width characters inside
        "ku​rva",
        // English
        "fuck", "fucking", "wtf", "shit", "bullshit", "bitch", "f*ck", "sh*t", "stfu"
    )

    private val innocent = listOf(
        // shares a stem
        "szarvas", "Szarvas", "a szarvasok", "szarvasmarha", "szarv", "szarka", "szaru", "szaruhártya",
        "száraz", "szaraz", "szárad", "szarad", "száradt", "kiszáradt", "kiszaradt", "szárít",
        "szarit", "szárny", "szarny", "szár", "a virág szára", "huszár", "huszar", "kaszárnya",
        "leszármazott", "leszarmazott", "Szarajevó", "szardínia",
        "faszén", "faszen", "faszobor", "faszálka", "faszalka", "faszag", "faszerkezet", "faszeg",
        "faszék", "faszínű", "fa szobor", "fasírt", "fasirt",
        "basszus", "basszusgitár", "basszista", "baszk", "baszkok", "Baszkföld", "baszkul",
        "Baszra", "ambasszador", "bazsalikom", "Bazsi",
        "spenót", "spenot", "spinát", "spinat", "piñata", "pinata", "Pina colada", "pinty",
        "segít", "segit", "segítség", "segitseg", "segéd", "seged", "segítek", "Segesvár",
        "pocsolya", "pocsék", "pocsek", "Pócs Balázs", "kócsag", "kocsag", "kocsi", "Kocsis",
        "buzgó", "buzgo", "buzogány", "Buzinkay",
        "picsog", "pici", "picike", "gecsemadár",
        // everyday sentences, also without accents
        "Szia, mit csinálsz?", "szia mit csinalsz", "Holnap megyünk a boltba.", "holnap megyunk a boltba",
        "Segítesz a leckében?", "segitesz a leckeben", "A szarvas a réten áll.", "a szarvas a reten all",
        "Kérek spenótot és fasírtot.", "kerek spenotot es fasirtot", "Anya főz.", "Kész a házi?",
        "kesz a hazi", "Jó éjt!", "Mikor jössz haza?", "mikor jossz haza", "Mi a helyzet?",
        "Ma esett az eső.", "A száraz levelek zörögnek.", "a szaraz levelek zorognek",
        "Ki szárítja a ruhát?", "Megyek edzésre.", "Sárga a fa szobor.", "A basszus túl hangos.",
        "a basszus tul hangos", "Kocsival megyünk Pécsre.", "kocsival megyunk pecsre",
        "Szeged, Debrecen, Szarvas, Szolnok, Kaposvár", "Budapest Pest Buda",
        "Zsófi, Bence, Szabolcs, Basa Péter, Kurucz Anna", "Kovács Gergely",
        "Gábor ma nem jön", "a hűtőben van a spenót", "Faszén kell a grillhez.",
        "faszen kell a grillhez", "huszárok és katonák", "Nagyon szép a szarvasbogár.",
        "Nem tudom, segítenél?", "ok", "oké", "köszi", "koszi", "jó", "jo", "na", "pi", "ki",
        "2023 12 16", "5*3=15", "a*b", "Szia*", "1. feladat", "Lol xd", "pass", "class", "assess",
        "Scunthorpe", "shiitake", "cocktail", "Dickens", "assessment", "passport", "glass", "bass",
        "le száll", "le szallt", "be szaladt", "Kurd", "kurzus", "kurtán",
        "Bazsa", "szobor", "szoba", "fa szál", "fakanál", "fakocka"
    )

    @Test
    fun findsSwearing() {
        val missed = hits.filter { !HungarianProfanity.contains(it) }
        assertTrue("missed: $missed", missed.isEmpty())
    }

    @Test
    fun leavesInnocentWordsAlone() {
        val wrong = innocent.filter { HungarianProfanity.contains(it) }.map { it to HungarianProfanity.firstMatch(it) }
        assertTrue("flagged: $wrong", wrong.isEmpty())
    }

    @Test
    fun accentDecidesBetweenStalkAndSwearWord() {
        assertTrue(HungarianProfanity.contains("szar"))
        assertEquals(null, HungarianProfanity.firstMatch("szár"))
        assertTrue(HungarianProfanity.contains("pöcs"))
        assertTrue(HungarianProfanity.contains("pöcsös"))
        assertEquals(null, HungarianProfanity.firstMatch("Pócs"))
        assertEquals(null, HungarianProfanity.firstMatch("pocsolya"))
    }

    @Test
    fun onlyTheTailOfLongTextIsRead() {
        val long = "a".repeat(2000) + " kurva"
        assertTrue(HungarianProfanity.contains(long))
        val early = "kurva " + "szia ".repeat(200)
        assertEquals(null, HungarianProfanity.firstMatch(early))
    }

    @Test
    fun blankTextIsFine() {
        assertEquals(null, HungarianProfanity.firstMatch(""))
        assertEquals(null, HungarianProfanity.firstMatch("   "))
    }
}

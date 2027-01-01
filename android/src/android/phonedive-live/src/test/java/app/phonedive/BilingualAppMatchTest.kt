package app.phonedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BilingualAppMatchTest {
    private val installed = listOf(
        "Al Ameed Coffee", "Starbucks Coffee", "Caribou Coffee", "Dimitri's Coffee",
        "Almosafer", "Shawarmer", "Bank of Jordan", "Jordan Islamic Bank", "Bank al Etihad",
        "Arab Bank", "Zain Cash", "Carrefour", "McDonald's", "Mrsool", "Jahez", "Shahid",
        "Dukkan", "CapCut", "Media", "Phone", "PhoneDive", "HungerStation", "AlRajhi"
    ).map { it to it }

    @Test
    fun matchesArabicSpokenBrandNamesToEnglishInstalledApps() {
        assertEquals("Al Ameed Coffee", BilingualAppMatch.bestMatch("بن العميد", installed))
        assertEquals("Al Ameed Coffee", BilingualAppMatch.bestMatch("تطبيق بن العميد", installed))
        assertEquals("Al Ameed Coffee", BilingualAppMatch.bestMatch("العميد", installed))
        assertEquals("Al Ameed Coffee", BilingualAppMatch.bestMatch("قهوة العميد", installed))
        assertEquals("Dimitri's Coffee", BilingualAppMatch.bestMatch("قهوة ديمتريز", installed))
        assertEquals("Caribou Coffee", BilingualAppMatch.bestMatch("كاريبو كوفي", installed))
        assertEquals("Starbucks Coffee", BilingualAppMatch.bestMatch("ستاربكس", installed))
        assertEquals("Almosafer", BilingualAppMatch.bestMatch("تطبيق المسافر", installed))
        assertEquals("Shawarmer", BilingualAppMatch.bestMatch("شاورمر", installed))
        assertEquals("Bank of Jordan", BilingualAppMatch.bestMatch("بنك الاردن", installed))
        assertEquals("Jordan Islamic Bank", BilingualAppMatch.bestMatch("البنك الاسلامي الاردني", installed))
        assertEquals("Bank al Etihad", BilingualAppMatch.bestMatch("بنك الاتحاد", installed))
        assertEquals("Arab Bank", BilingualAppMatch.bestMatch("البنك العربي", installed))
        assertEquals("Zain Cash", BilingualAppMatch.bestMatch("زين كاش", installed))
        assertEquals("Carrefour", BilingualAppMatch.bestMatch("كارفور", installed))
        assertEquals("McDonald's", BilingualAppMatch.bestMatch("ماكدونالدز", installed))
        assertEquals("Mrsool", BilingualAppMatch.bestMatch("مرسول", installed))
        assertEquals("Jahez", BilingualAppMatch.bestMatch("جاهز", installed))
        assertEquals("Shahid", BilingualAppMatch.bestMatch("شاهد", installed))
        assertEquals("Dukkan", BilingualAppMatch.bestMatch("دكان", installed))
        assertEquals("CapCut", BilingualAppMatch.bestMatch("كاب كات", installed))
        assertEquals("HungerStation", BilingualAppMatch.bestMatch("هنقرستيشن", installed))
        assertEquals("AlRajhi", BilingualAppMatch.bestMatch("الراجحي", installed))
    }

    @Test
    fun doesNotFalseMatchDifferentBrandsOnGenericCategoryWordOrConsonantCollision() {
        val withoutAmeed = installed.filter { it.first != "Al Ameed Coffee" }
        assertNull(BilingualAppMatch.bestMatch("بن العميد", withoutAmeed))
        assertNull(BilingualAppMatch.bestMatch("العميد", withoutAmeed))
    }
}

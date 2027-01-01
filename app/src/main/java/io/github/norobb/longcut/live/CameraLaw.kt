package io.github.norobb.longcut.live

enum class CameraUse { FixedOnly, Prohibited, Unsubstantiated }
data class CameraLawEntry(val country: String, val use: CameraUse, val source: String?, val checked: String?)

/** Without proof the warning stays off by default. Average speed checks count as fixed installations. */
object CameraLaw {
    private const val CHECKED = "2026-12-25"

    private val entries = listOf(
        entry("DE", CameraUse.Prohibited, "StVO §23(1c), https://www.gesetze-im-internet.de/stvo_2013/__23.html"),
        entry("FR", CameraUse.Prohibited, "Code de la route R413-15, https://www.legifrance.gouv.fr/affichCodeArticle.do?idArticle=LEGIARTI000006842205"),
        entry("CH", CameraUse.Prohibited, "SVG Art. 98a, https://www.fedlex.admin.ch/eli/cc/1959/679_705_685/de"),
        entry("IT", CameraUse.Prohibited, "Codice della Strada Art. 45(9-bis, 9-ter), https://www.normattiva.it/uri-res/N2Ls?urn:nir:stato:decreto.legislativo:1992-04-30;285!vig="),
        entry("ES", CameraUse.FixedOnly, "DGT, 2019-08-06, https://www-pr.dgt.es/es/reportajes/2019/08AGOSTO/0806-Avisar-legal-detectar-no.shtml"),
        entry("GB", CameraUse.FixedOnly, "Ask the Police, https://www.askthe.police.uk/faq/?id=11a6b302-4475-ec11-8943-0022480702b6"),
        entry("NL", CameraUse.FixedOnly, "Besluit voertuigen Art. 3, https://zoek.officielebekendmakingen.nl/stb-2009-143.html"),
        // Only New York is proven; other states have not been checked.
        entry("US", CameraUse.FixedOnly, "New York VTL §397-a, https://www.nysenate.gov/legislation/laws/VAT/397-A"),
    ).associateBy { it.country }

    private fun entry(country: String, use: CameraUse, source: String) = CameraLawEntry(country, use, source, CHECKED)

    fun forCountry(iso: String): CameraLawEntry =
        entries[iso.uppercase()] ?: CameraLawEntry(iso.uppercase(), CameraUse.Unsubstantiated, null, null)

    fun enabledByDefault(iso: String) = forCountry(iso).use == CameraUse.FixedOnly
}

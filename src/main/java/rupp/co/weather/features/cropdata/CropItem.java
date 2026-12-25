package rupp.co.weather.features.cropdata;

import java.util.Optional;

/**
 * What a number can be about. Farmers sell some crops in several forms with their own price, for example paddy by
 * variety, while the survey gives one average for all of them ({@link #averageItem()}).
 */
public enum CropItem {
    RICE_ORDINARY("RICE", "Ordinary rice", "ស្រូវធម្មតា", false),
    RICE_FRAGRANT("RICE", "Fragrant rice", "ស្រូវក្រអូប", false),
    RICE_OM("RICE", "OM, wet paddy", "ស្រូវអូអឹម (OM) សើម", true, RICE_ORDINARY),
    RICE_IR504("RICE", "IR 504, wet paddy", "ស្រូវអ៊ីអ៊ែរ ៥០៤ សើម", true, RICE_ORDINARY),
    RICE_SENKRAOB("RICE", "Sen Kra Ob (fragrant), wet paddy", "ស្រូវសែនក្រអូប សើម", true, RICE_FRAGRANT),
    CASSAVA("CASSAVA", "Cassava", "ដំឡូងមី", false),
    CASSAVA_NEAR("CASSAVA", "Fresh roots, near an export road", "មើមស្រស់ ជិតផ្លូវនាំចេញ", true, CASSAVA),
    CASSAVA_FAR("CASSAVA", "Fresh roots, remote area", "មើមស្រស់ តំបន់ដាច់ស្រយាល", true, CASSAVA),
    /** The survey does not say whether its corn is grain or whole cobs, so this average is never multiplied. */
    CORN("CORN", "Corn", "ពោត", false),
    CORN_GRAIN("CORN", "Red corn grain, about 30% moisture", "ពោតក្រហមគ្រាប់ សំណើមប្រហែល ៣០%", true, CORN),
    CORN_COB("CORN", "Red corn cobs", "ពោតក្រហមទាំងស្នូល", true, CORN),
    PEPPER("PEPPER", "Black pepper, standard", "ម្រេចខ្មៅ ធម្មតា", true),
    MANGO("MANGO", "Mango", "ស្វាយ", true, null, "Mango (ripe)", null),
    CASHEW("CASHEW", "Raw cashew nuts", "គ្រាប់ស្វាយចន្ទីឆៅ", true),
    BANANA("BANANA", "Banana", "ចេក", true, null, "Bananas (ripe)", null),
    JACKFRUIT("JACKFRUIT", "Jackfruit", "ខ្នុរ", true),
    ORANGE("ORANGE", "Orange", "ក្រូចពោធិ៍សាត់", true),
    COCONUT("COCONUT", "Coconut", "ដូង", true),
    SUGARCANE("SUGARCANE", "Sugarcane", "អំពៅ", true),
    EGGPLANT("EGGPLANT", "Eggplant", "ត្រប់", true, null, "Eggplants", null),
    SOYBEAN("SOYBEAN", "Soybean", "សណ្ដែកសៀង", true, null, "Soybeans (dry)", "236"),
    /** WFP does not say whether its groundnuts are shelled, and this average is in the shell, so no market price. */
    PEANUT("PEANUT", "Peanut (in shell)", "សណ្ដែកដី (ទាំងសំបក)", true, null, null, "242"),
    SESAME("SESAME", "Sesame", "ល្ង", true, null, null, "289"),
    WATER_SPINACH("VEGETABLES", "Water spinach", "ត្រកួន", true, null, "Water spinach", null),
    CHINESE_KALE("VEGETABLES", "Chinese kale", "ខាត់ណា", true, null, "Kale (chinese)", null),
    AMARANTH("VEGETABLES", "Amaranth", "ផ្ទី", true, null, "Amaranth (spineless, fresh)", null),
    USD(null, "US dollar", "ដុល្លារអាមេរិក", false);

    /** The crop on the website. RICE covers wet-season and dry-season rice. */
    public final String crop;
    public final String nameEn;
    public final String nameKh;
    /** False for a name that only carries an average for other items. */
    public final boolean sold;
    private final CropItem averageOf;
    /** The exact name in the WFP price file, or null. */
    public final String wfpName;
    /** The item code in FAOSTAT, or null. */
    public final String faoCode;

    CropItem(String crop, String nameEn, String nameKh, boolean sold) {
        this(crop, nameEn, nameKh, sold, null);
    }

    CropItem(String crop, String nameEn, String nameKh, boolean sold, CropItem averageOf) {
        this(crop, nameEn, nameKh, sold, averageOf, null, null);
    }

    CropItem(String crop, String nameEn, String nameKh, boolean sold, CropItem averageOf, String wfpName, String faoCode) {
        this.crop = crop;
        this.nameEn = nameEn;
        this.nameKh = nameKh;
        this.sold = sold;
        this.averageOf = averageOf;
        this.wfpName = wfpName;
        this.faoCode = faoCode;
    }

    /** The item that holds the average harvest for this one, often itself. */
    public CropItem averageItem() {
        return averageOf == null ? this : averageOf;
    }

    public static Optional<CropItem> of(String code) {
        for (CropItem item : values()) if (item.name().equals(code)) return Optional.of(item);
        return Optional.empty();
    }
}

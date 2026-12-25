package rupp.co.weather.features.ai.service;

import rupp.co.weather.features.agriculture.dto.CropProfileDto;
import rupp.co.weather.features.location.dto.ProvinceDto;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Finds the crop named in a question. "price" is not rice, and the province ស្វាយរៀង is not mango (ស្វាយ). */
final class CropNameMatcher {

    private record Name(String text, String code) {}

    private static final List<Name> COMMON = List.of(
            new Name("dry rice", "RICE_DRY"), new Name("dry-season rice", "RICE_DRY"), new Name("dry season rice", "RICE_DRY"),
            new Name("ស្រូវប្រាំង", "RICE_DRY"),
            new Name("rice", "RICE_WET"), new Name("ស្រូវ", "RICE_WET"),
            new Name("corn", "CORN"), new Name("maize", "CORN"), new Name("ពោត", "CORN"),
            new Name("cassava", "CASSAVA"), new Name("ដំឡូងមី", "CASSAVA"),
            new Name("pepper", "PEPPER"), new Name("ម្រេច", "PEPPER"),
            new Name("cashew", "CASHEW"), new Name("ស្វាយចន្ទី", "CASHEW"),
            new Name("mango", "MANGO"), new Name("mangoes", "MANGO"), new Name("ស្វាយ", "MANGO"));

    private CropNameMatcher() {}

    static String find(String question, List<CropProfileDto> crops, List<ProvinceDto> provinces) {
        String text = question.toLowerCase(Locale.ROOT).replace("ស្វាយរៀង", " ");
        if (provinces != null) {
            for (ProvinceDto p : provinces) {
                if (p.nameEn() != null && !p.nameEn().isBlank()) text = text.replace(p.nameEn().trim().toLowerCase(Locale.ROOT), " ");
                String kh = p.nameKh() == null ? "" : p.nameKh().replace("រាជធានី", "").replace("ខេត្ត", "").trim();
                if (kh.length() >= 2) text = text.replace(kh, " ");
            }
        }
        List<Name> names = new ArrayList<>();
        if (crops != null) {
            for (CropProfileDto c : crops) {
                if (c.code() == null) continue;
                for (String name : new String[]{c.code(), c.nameEn(), c.nameKh()}) {
                    if (name != null && !name.isBlank()) names.add(new Name(name.trim().toLowerCase(Locale.ROOT), c.code()));
                }
            }
        }
        names.addAll(COMMON);
        // The longest name wins, so "cashew" in Khmer (ស្វាយចន្ទី) is not read as mango (ស្វាយ).
        names.sort(Comparator.comparingInt((Name n) -> n.text().length()).reversed());
        for (Name name : names) if (mentions(text, name.text())) return name.code();
        return null;
    }

    private static boolean mentions(String text, String name) {
        // Khmer is written without spaces between words, so whole-word matching only works for Latin letters.
        if (name.codePoints().anyMatch(c -> c >= 0x1780 && c <= 0x17FF)) return text.contains(name);
        return Pattern.compile("(?<![a-z0-9_])" + Pattern.quote(name) + "s?(?![a-z0-9_])").matcher(text).find();
    }
}

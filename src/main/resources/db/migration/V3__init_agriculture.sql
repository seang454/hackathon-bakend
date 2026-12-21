CREATE TABLE crop_profiles (
    code VARCHAR(32) PRIMARY KEY,
    name_en VARCHAR(100) NOT NULL,
    name_kh VARCHAR(100) NOT NULL,
    min_temp_c DOUBLE PRECISION NOT NULL,
    max_temp_c DOUBLE PRECISION NOT NULL,
    max_spray_wind_kph DOUBLE PRECISION NOT NULL,
    daily_water_need_mm DOUBLE PRECISION NOT NULL,
    min_soil_moisture DOUBLE PRECISION NOT NULL,
    description_en TEXT,
    description_kh TEXT
);

INSERT INTO crop_profiles (code, name_en, name_kh, min_temp_c, max_temp_c, max_spray_wind_kph, daily_water_need_mm, min_soil_moisture, description_en, description_kh)
VALUES
('RICE_WET', 'Wet-Season Rice', 'ស្រូវវស្សា', 22.0, 35.0, 12.0, 5.5, 0.28, 'Rain-fed paddy rice grown across Cambodia''s lowland plains.', 'ស្រូវវស្សាដាំដុះនៅតំបន់ទំនាបប្រទេសកម្ពុជា។'),
('RICE_DRY', 'Dry-Season Rice', 'ស្រូវប្រាំង', 22.0, 36.0, 12.0, 6.5, 0.30, 'Irrigated dry-season rice requiring regular water balance monitoring.', 'ស្រូវប្រាំងដែលត្រូវការការគ្រប់គ្រងទឹកស្រោចស្រពជាប្រចាំ។'),
('CASSAVA', 'Cassava', 'ដំឡូងមី', 20.0, 36.0, 14.0, 3.5, 0.16, 'Drought-tolerant upland root crop sensitive to prolonged waterlogging.', 'ដំណាំដំឡូងមីធន់នឹងភាពរាំងស្ងួត ប៉ុន្តែមិនធន់នឹងការលិចទឹកយូរឡើយ។'),
('PEPPER', 'Black Pepper', 'ម្រេច', 20.0, 34.0, 10.0, 4.5, 0.22, 'High-value spice crop sensitive to heavy wind, high heat, and fungal humidity.', 'ដំណាំម្រេចមានតម្លៃខ្ពស់ ងាយរងផលប៉ះពាល់ពីខ្យល់ខ្លាំង និងសំណើមខ្ពស់។'),
('CORN', 'Corn / Maize', 'ពោត', 18.0, 35.0, 12.0, 4.8, 0.20, 'Field maize requiring steady moisture during flowering and dry sun for harvest.', 'ដំណាំពោតត្រូវការសំណើមស្មើល្អពេលចេញផ្កា និងពន្លឺថ្ងៃស្ងួតពេលប្រមូលផល។'),
('VEGETABLES', 'Leafy Vegetables', 'បន្លែស្លឹក', 18.0, 33.0, 10.0, 5.0, 0.24, 'Fast-growing market vegetables sensitive to heat stress and heavy rain.', 'បន្លែស្លឹកឆាប់ធំធាត់ ងាយរងផលប៉ះពាល់ពីកម្តៅខ្លាំង និងភ្លៀងធ្លាក់ខ្លាំង។');

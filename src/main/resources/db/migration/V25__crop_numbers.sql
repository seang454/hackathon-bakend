-- Average harvests, prices and the dollar rate, each with its date and source. The website and the AI both read them here.
-- Nothing is overwritten: the newest ACTIVE row of a kind and item is the one in use, so taking it back shows the one before.
CREATE TABLE crop_values (
    id BIGSERIAL PRIMARY KEY,
    kind VARCHAR(10) NOT NULL CHECK (kind IN ('AVERAGE','PRICE','MARKET','USD_RATE')),
    item VARCHAR(40) NOT NULL,
    -- Average: kg per harvested hectare. Price and market: riel per kg. Rate: riel per dollar.
    low NUMERIC(12,2) NOT NULL CHECK (low > 0),
    high NUMERIC(12,2) NOT NULL,
    -- Only for market prices: the middle price, and how many markets reported one.
    middle NUMERIC(12,2),
    places INT,
    value_date DATE NOT NULL,
    where_en VARCHAR(120),
    where_kh VARCHAR(120),
    source_en VARCHAR(200) NOT NULL,
    source_kh VARCHAR(200) NOT NULL,
    source_url VARCHAR(500) NOT NULL CHECK (source_url LIKE 'https://%'),
    origin VARCHAR(10) NOT NULL CHECK (origin IN ('SEED','ADMIN','WFP','FAOSTAT')),
    -- WAITING numbers came from an import and are shown to nobody but the administrators.
    status VARCHAR(10) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','WAITING','REJECTED')),
    note VARCHAR(300),
    created_by BIGINT REFERENCES users(id) ON DELETE SET NULL,
    decided_by BIGINT REFERENCES users(id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    decided_at TIMESTAMPTZ,
    CHECK (high >= low)
);
CREATE INDEX idx_crop_values_current ON crop_values (kind, item, value_date DESC, id DESC) WHERE status = 'ACTIVE';
-- An import never adds the same number twice, also not after an administrator refused it.
CREATE UNIQUE INDEX uq_crop_values_import ON crop_values (origin, kind, item, value_date, low, high) WHERE origin IN ('WFP','FAOSTAT');

-- The last time each open data source was asked.
CREATE TABLE crop_data_checks (
    source VARCHAR(10) PRIMARY KEY,
    checked_at TIMESTAMPTZ NOT NULL,
    ok BOOLEAN NOT NULL,
    message VARCHAR(300) NOT NULL
);

INSERT INTO crop_values (kind, item, low, high, value_date, where_en, where_kh, source_en, source_kh, source_url, origin) VALUES
('AVERAGE','RICE_ORDINARY',3200,3200,'2024-06-30',NULL,NULL,'Cambodia Agriculture Survey 2024, National Institute of Statistics','អង្កេតកសិកម្មកម្ពុជា ឆ្នាំ២០២៤ វិទ្យាស្ថានជាតិស្ថិតិ','https://nis.gov.kh/nis/CAS/2024/Cambodia_Agriculture_Survey_2024.pdf','SEED'),
('AVERAGE','RICE_FRAGRANT',2360,2360,'2024-06-30',NULL,NULL,'Cambodia Agriculture Survey 2024, National Institute of Statistics','អង្កេតកសិកម្មកម្ពុជា ឆ្នាំ២០២៤ វិទ្យាស្ថានជាតិស្ថិតិ','https://nis.gov.kh/nis/CAS/2024/Cambodia_Agriculture_Survey_2024.pdf','SEED'),
('AVERAGE','CASSAVA',12690,12690,'2024-06-30',NULL,NULL,'Cambodia Agriculture Survey 2024, National Institute of Statistics','អង្កេតកសិកម្មកម្ពុជា ឆ្នាំ២០២៤ វិទ្យាស្ថានជាតិស្ថិតិ','https://nis.gov.kh/nis/CAS/2024/Cambodia_Agriculture_Survey_2024.pdf','SEED'),
('AVERAGE','CORN',5720,5720,'2024-06-30',NULL,NULL,'Cambodia Agriculture Survey 2024, National Institute of Statistics','អង្កេតកសិកម្មកម្ពុជា ឆ្នាំ២០២៤ វិទ្យាស្ថានជាតិស្ថិតិ','https://nis.gov.kh/nis/CAS/2024/Cambodia_Agriculture_Survey_2024.pdf','SEED'),
('AVERAGE','MANGO',6560,6560,'2024-06-30',NULL,NULL,'Cambodia Agriculture Survey 2024, National Institute of Statistics','អង្កេតកសិកម្មកម្ពុជា ឆ្នាំ២០២៤ វិទ្យាស្ថានជាតិស្ថិតិ','https://nis.gov.kh/nis/CAS/2024/Cambodia_Agriculture_Survey_2024.pdf','SEED'),
('AVERAGE','CASHEW',810,810,'2024-06-30',NULL,NULL,'Cambodia Agriculture Survey 2024, National Institute of Statistics','អង្កេតកសិកម្មកម្ពុជា ឆ្នាំ២០២៤ វិទ្យាស្ថានជាតិស្ថិតិ','https://nis.gov.kh/nis/CAS/2024/Cambodia_Agriculture_Survey_2024.pdf','SEED'),
('AVERAGE','BANANA',6880,6880,'2024-06-30',NULL,NULL,'Cambodia Agriculture Survey 2024, National Institute of Statistics','អង្កេតកសិកម្មកម្ពុជា ឆ្នាំ២០២៤ វិទ្យាស្ថានជាតិស្ថិតិ','https://nis.gov.kh/nis/CAS/2024/Cambodia_Agriculture_Survey_2024.pdf','SEED'),
('AVERAGE','JACKFRUIT',5650,5650,'2024-06-30',NULL,NULL,'Cambodia Agriculture Survey 2024, National Institute of Statistics','អង្កេតកសិកម្មកម្ពុជា ឆ្នាំ២០២៤ វិទ្យាស្ថានជាតិស្ថិតិ','https://nis.gov.kh/nis/CAS/2024/Cambodia_Agriculture_Survey_2024.pdf','SEED'),
('AVERAGE','ORANGE',3930,3930,'2024-06-30',NULL,NULL,'Cambodia Agriculture Survey 2024, National Institute of Statistics','អង្កេតកសិកម្មកម្ពុជា ឆ្នាំ២០២៤ វិទ្យាស្ថានជាតិស្ថិតិ','https://nis.gov.kh/nis/CAS/2024/Cambodia_Agriculture_Survey_2024.pdf','SEED'),
('AVERAGE','COCONUT',9470,9470,'2024-06-30',NULL,NULL,'Cambodia Agriculture Survey 2024, National Institute of Statistics','អង្កេតកសិកម្មកម្ពុជា ឆ្នាំ២០២៤ វិទ្យាស្ថានជាតិស្ថិតិ','https://nis.gov.kh/nis/CAS/2024/Cambodia_Agriculture_Survey_2024.pdf','SEED'),
('AVERAGE','SUGARCANE',14000,14000,'2024-06-30',NULL,NULL,'Cambodia Agriculture Survey 2024, National Institute of Statistics','អង្កេតកសិកម្មកម្ពុជា ឆ្នាំ២០២៤ វិទ្យាស្ថានជាតិស្ថិតិ','https://nis.gov.kh/nis/CAS/2024/Cambodia_Agriculture_Survey_2024.pdf','SEED'),
('AVERAGE','EGGPLANT',9320,9320,'2024-06-30',NULL,NULL,'Cambodia Agriculture Survey 2024, National Institute of Statistics','អង្កេតកសិកម្មកម្ពុជា ឆ្នាំ២០២៤ វិទ្យាស្ថានជាតិស្ថិតិ','https://nis.gov.kh/nis/CAS/2024/Cambodia_Agriculture_Survey_2024.pdf','SEED'),
('AVERAGE','SOYBEAN',1457.1,1457.1,'2024-12-31',NULL,NULL,'FAO, FAOSTAT (CC BY 4.0)','FAO, FAOSTAT (CC BY 4.0)','https://www.fao.org/faostat/en/#data/QCL','FAOSTAT'),
('AVERAGE','PEANUT',1200,1200,'2024-12-31',NULL,NULL,'FAO, FAOSTAT (CC BY 4.0)','FAO, FAOSTAT (CC BY 4.0)','https://www.fao.org/faostat/en/#data/QCL','FAOSTAT'),
('AVERAGE','SESAME',769.2,769.2,'2024-12-31',NULL,NULL,'FAO, FAOSTAT (CC BY 4.0)','FAO, FAOSTAT (CC BY 4.0)','https://www.fao.org/faostat/en/#data/QCL','FAOSTAT'),
('PRICE','RICE_OM',920,1020,'2026-07-31','at the field, several provinces','នៅស្រែ ក្នុងខេត្តមួយចំនួន','Cambodia Rice Federation, reported by The One News Asia','សហព័ន្ធស្រូវអង្ករកម្ពុជា ផ្សាយដោយ The One News Asia','https://theonenewsasia.com/posts/2cn5hd3','SEED'),
('PRICE','RICE_IR504',880,960,'2026-07-31','Prey Veng, Takeo, Kandal','ព្រៃវែង តាកែវ កណ្ដាល','Cambodia Rice Federation, reported by The One News Asia','សហព័ន្ធស្រូវអង្ករកម្ពុជា ផ្សាយដោយ The One News Asia','https://theonenewsasia.com/posts/2cn5hd3','SEED'),
('PRICE','RICE_SENKRAOB',1080,1150,'2026-07-31','Banteay Meanchey, Kampong Cham','បន្ទាយមានជ័យ កំពង់ចាម','Cambodia Rice Federation, reported by The One News Asia','សហព័ន្ធស្រូវអង្ករកម្ពុជា ផ្សាយដោយ The One News Asia','https://theonenewsasia.com/posts/2cn5hd3','SEED'),
('PRICE','CASSAVA_NEAR',500,600,'2026-10-29','near major export routes','ជិតផ្លូវនាំចេញធំៗ','Cambodian Cassava Farmers Association, reported by Cambodianess','សមាគមកសិករដំឡូងមីកម្ពុជា ផ្សាយដោយ Cambodianess','https://cambodianess.com/index.php/article/cambodias-cassava-farmers-need-more-than-easier-exports-to-get-better-prices','SEED'),
('PRICE','CASSAVA_FAR',200,400,'2026-10-29','remote areas','តំបន់ដាច់ស្រយាល','Cambodian Cassava Farmers Association, reported by Cambodianess','សមាគមកសិករដំឡូងមីកម្ពុជា ផ្សាយដោយ Cambodianess','https://cambodianess.com/index.php/article/cambodias-cassava-farmers-need-more-than-easier-exports-to-get-better-prices','SEED'),
('PRICE','CORN_GRAIN',860,870,'2026-12-23','Pailin','ប៉ៃលិន','Farmers and buyers, reported by Kampuchea Thmey','កសិករ និងអ្នកប្រមូលទិញ ផ្សាយដោយ កម្ពុជាថ្មី','https://www.kampucheathmey.com/local-news/1233356','SEED'),
('PRICE','CORN_COB',660,700,'2026-12-23','Pailin','ប៉ៃលិន','Farmers and buyers, reported by Kampuchea Thmey','កសិករ និងអ្នកប្រមូលទិញ ផ្សាយដោយ កម្ពុជាថ្មី','https://www.kampucheathmey.com/local-news/1233356','SEED'),
('PRICE','PEPPER',25000,26500,'2026-01-27','Cambodian market','ទីផ្សារក្នុងស្រុក','Cambodia Pepper and Spices Federation, reported by Kampuchea Thmey','សហព័ន្ធម្រេច និងគ្រឿងទេសកម្ពុជា ផ្សាយដោយ កម្ពុជាថ្មី','https://en.kampucheathmey.com/economy/1113221/','SEED'),
('PRICE','CASHEW',8200,8200,'2026-07-24','Cambodian market','ទីផ្សារក្នុងស្រុក','Cashew Nut Association of Cambodia, reported by Cambodianess','សមាគមស្វាយចន្ទីកម្ពុជា ផ្សាយដោយ Cambodianess','https://cambodianess.com/article/cambodias-raw-cashew-nut-exports-hit-175-bln-usd-in-h1-2026','SEED'),
('USD_RATE','USD',4084,4084,'2026-12-25',NULL,NULL,'National Bank of Cambodia','ធនាគារជាតិនៃកម្ពុជា','https://www.tax.gov.kh/en/exchange-rate','SEED');

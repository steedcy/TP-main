-- V48: 规范值机柜台点位命名与分类、区分东西候机厅，并将重复的“餐饮/商店”替换为常见机场候机楼品牌名称

-- 1. 恢复 CHECKIN_WEST / CHECKIN_EAST 为值机柜台分类与明确中文名称，并区分东西侧候机厅
UPDATE terminal_pois
SET poi_name = '西侧值机柜台', category = 'CHECKIN', updated_at = CURRENT_TIMESTAMP
WHERE poi_code = 'CHECKIN_WEST';

UPDATE terminal_pois
SET poi_name = '东侧值机柜台', category = 'CHECKIN', updated_at = CURRENT_TIMESTAMP
WHERE poi_code = 'CHECKIN_EAST';

UPDATE terminal_pois
SET poi_name = '西侧候机厅', updated_at = CURRENT_TIMESTAMP
WHERE poi_code = 'FAC_LOUNGE_MW';

UPDATE terminal_pois
SET poi_name = '东侧候机厅', updated_at = CURRENT_TIMESTAMP
WHERE poi_code = 'FAC_LOUNGE_ME';

-- 2. 将餐饮点位替换为常见机场候机楼餐饮品牌名称
UPDATE terminal_pois
SET poi_name = '星巴克咖啡', updated_at = CURRENT_TIMESTAMP
WHERE poi_code = 'SHOP_FOOD_MW1';

UPDATE terminal_pois
SET poi_name = '肯德基餐厅', updated_at = CURRENT_TIMESTAMP
WHERE poi_code = 'SHOP_FOOD_ME1';

UPDATE terminal_pois
SET poi_name = '味千拉面', updated_at = CURRENT_TIMESTAMP
WHERE poi_code = 'SHOP_FOOD_S1';

-- 3. 将商店点位替换为常见机场候机楼商铺品牌名称
UPDATE terminal_pois
SET poi_name = '中免日上免税店', updated_at = CURRENT_TIMESTAMP
WHERE poi_code = 'SHOP_MW1';

UPDATE terminal_pois
SET poi_name = '中信书店', updated_at = CURRENT_TIMESTAMP
WHERE poi_code = 'SHOP_MW2';

UPDATE terminal_pois
SET poi_name = '全家便利店', updated_at = CURRENT_TIMESTAMP
WHERE poi_code = 'SHOP_ME1';

UPDATE terminal_pois
SET poi_name = '航旅特产馆', updated_at = CURRENT_TIMESTAMP
WHERE poi_code = 'SHOP_ME2';

UPDATE terminal_pois
SET poi_name = '罗森便利店', updated_at = CURRENT_TIMESTAMP
WHERE poi_code = 'SHOP_S2';

package com.blindassist.app.detect

/**
 * COCO-80 classes (the stock YOLOv8n training set) in Traditional Chinese, plus the typical
 * real-world height of the classes that matter as walking obstacles. The height drives the
 * single-camera distance estimate until the stereo pair is available.
 *
 * COCO has no "construction fence" class; that needs a custom-trained model later.
 */
object CocoLabels {
    val NAMES = arrayOf(
        "人", "腳踏車", "汽車", "機車", "飛機", "公車", "火車", "卡車", "船", "紅綠燈",
        "消防栓", "停車標誌", "停車收費器", "長椅", "鳥", "貓", "狗", "馬", "羊", "牛",
        "大象", "熊", "斑馬", "長頸鹿", "背包", "雨傘", "手提包", "領帶", "行李箱", "飛盤",
        "滑雪板", "滑雪板", "球", "風箏", "球棒", "棒球手套", "滑板", "衝浪板", "網球拍", "瓶子",
        "酒杯", "杯子", "叉子", "刀子", "湯匙", "碗", "香蕉", "蘋果", "三明治", "橘子",
        "花椰菜", "紅蘿蔔", "熱狗", "披薩", "甜甜圈", "蛋糕", "椅子", "沙發", "盆栽", "床",
        "桌子", "馬桶", "電視", "筆電", "滑鼠", "遙控器", "鍵盤", "手機", "微波爐", "烤箱",
        "烤麵包機", "水槽", "冰箱", "書", "時鐘", "花瓶", "剪刀", "泰迪熊", "吹風機", "牙刷",
    )

    /** Typical object height in metres, for classes worth warning about while walking. */
    private val OBSTACLE_HEIGHT_M = mapOf(
        0 to 1.65f,  // 人
        1 to 1.0f,   // 腳踏車
        2 to 1.5f,   // 汽車
        3 to 1.1f,   // 機車
        5 to 3.0f,   // 公車
        7 to 2.8f,   // 卡車
        10 to 0.75f, // 消防栓
        11 to 0.75f, // 停車標誌（牌面）
        12 to 1.3f,  // 停車收費器
        13 to 0.85f, // 長椅
        15 to 0.3f,  // 貓
        16 to 0.5f,  // 狗
        24 to 0.45f, // 背包
        25 to 1.0f,  // 雨傘
        28 to 0.65f, // 行李箱
        56 to 0.9f,  // 椅子
        57 to 0.85f, // 沙發
        58 to 0.6f,  // 盆栽
        60 to 0.75f, // 桌子
        72 to 1.7f,  // 冰箱
    )

    fun nameOf(classId: Int): String = NAMES.getOrElse(classId) { "物體" }

    fun obstacleHeightM(classId: Int): Float? = OBSTACLE_HEIGHT_M[classId]
}

package com.aiaccounting.domain

/** 本机分类建议。仅返回分类路径，不假设用户数据库里的分类 id 或顺序。 */
object SmartCategory {
    data class Path(val parent: String, val child: String? = null)
    private data class Rule(val target: Path, val words: List<String>)
    private fun rule(parent: String, child: String?, vararg words: String) =
        Rule(Path(parent, child), words.toList())

    private val expenses = listOf(
        rule("住房", "水电", "水电费", "水费", "电费", "燃气费", "生活缴费", "国家电网", "南方电网"),
        rule("住房", "物业", "物业费", "物业服务"),
        rule("住房", "房租", "房租", "租金", "房屋租赁", "自如", "ziroom"),
        rule("通讯", "宽带", "宽带", "光纤续费"),
        rule("通讯", "话费", "话费", "流量包", "中国移动", "中国电信", "中国联通"),
        rule("交通", "公交地铁", "地铁", "公共交通", "公交", "乘车码", "轨道交通"),
        rule("交通", "打车", "滴滴", "高德打车", "出租车", "曹操出行", "网约车", "t3出行"),
        rule("交通", "停车", "停车费", "停车场", "停车缴费"),
        rule("交通", "加油", "加油站", "中国石油", "中国石化"),
        rule("交通", null, "火车票", "机票", "共享单车", "12306", "交通出行"),
        rule("娱乐", "运动健身", "乐刻", "健身", "游泳馆", "羽毛球馆", "运动户外"),
        rule("娱乐", "电影", "电影院", "影城", "电影票", "淘票票"),
        rule("娱乐", "演出", "大麦网", "演唱会", "音乐节", "剧院"),
        rule("娱乐", "足浴按摩", "足浴", "足疗", "推拿", "按摩店"),
        rule("娱乐", "电子游戏", "游戏充值", "steam", "游戏点卡"),
        rule("娱乐", "棋牌桌游", "棋牌", "桌游"),
        rule("医疗", "药品", "药房", "药店", "药品", "大药堂"),
        rule("医疗", "门诊", "医院", "门诊", "诊所", "挂号费"),
        rule("医疗", null, "医疗健康"),
        rule("餐饮", "饮品", "瑞幸", "luckin", "星巴克", "咖啡", "奶茶", "蜜雪冰城", "喜茶", "茶百道", "拿铁"),
        rule("餐饮", "外卖", "美团外卖", "饿了么", "外卖订单", "外卖配送"),
        rule("餐饮", "早餐", "早餐", "早点铺", "豆浆店"),
        rule("餐饮", "午餐", "午餐", "午饭"),
        rule("餐饮", "晚餐", "晚餐", "晚饭"),
        rule("餐饮", "零食", "零食", "烘焙", "甜品", "面包店"),
        rule("餐饮", null, "餐饮", "饭店", "火锅", "烧烤", "小吃", "面馆", "餐厅", "快餐", "肯德基", "麦当劳"),
        rule("购物", "家居", "靠垫", "抱枕", "家具", "家居", "宜家", "床上用品"),
        rule("购物", "服饰", "服饰", "服装", "优衣库", "衣裤", "运动鞋", "羽绒服"),
        rule("购物", "美妆", "美妆", "护肤", "化妆品"),
        rule("购物", "数码", "数码", "耳机", "充电器", "键盘", "手机壳"),
        rule("日用", null, "日用百货", "日用品", "超市", "便利店", "纸巾", "洗衣液"),
        rule("人情", "礼品", "礼品", "礼物"),
    )
    private val incomes = listOf(
        rule("工资", "加班费", "加班费"),
        rule("工资", "月薪", "工资", "代发薪资", "月薪"),
        rule("奖金", null, "年终奖", "奖金"),
        rule("理财", "利息", "利息", "结息"),
        rule("红包", null, "红包"),
    )

    /** 只在业务字段里匹配，不把订单页的广告、推荐或按钮当成商品名。 */
    fun suggest(type: TxType, merchant: String?, description: String?, hint: String?): Path? {
        val rules = if (type == TxType.EXPENSE) expenses else incomes
        fun match(value: String?): Path? {
            val text = MerchantMatcher.normalize(value.orEmpty())
            if (text.isEmpty()) return null
            return rules.firstOrNull { rule -> rule.words.any(text::contains) }?.target
        }
        val shop = match(merchant)
        val item = match(description)
        // 同一个商户可能收不同费用，例如自如的房租和水电、中国移动的话费和宽带。
        if (item?.child != null && (shop == null || shop.parent == item.parent)) return item
        return shop ?: item ?: match(hint)
    }

    fun product(texts: List<String>): String? {
        val labels = listOf("商品说明", "商品名称", "商品详情", "商品", "交易说明")
        for ((index, line) in texts.withIndex()) {
            val label = labels.firstOrNull { line == it || line.startsWith("$it：") || line.startsWith("$it:") }
                ?: continue
            val value = line.removePrefix(label).trimStart(' ', ':', '：')
                .ifEmpty { texts.getOrNull(index + 1).orEmpty() }
            if (value.isNotBlank()) return value.take(100)
        }
        return null
    }
}

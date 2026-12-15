package com.flashmall.agent;

import com.flashmall.agent.AgentModels.ParsedIntent;
import com.flashmall.seckill.SeckillModels.SeckillItem;
import com.flashmall.seckill.SeckillService;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * SearchAgent：双路混合检索 (Hybrid Search) + RRF 倒数秩融合 + 三级降级兜底：
 * - 路径 1：BM25 风格多字段加权关键词检索（含款号精确加权 + 裤子/内裤防误召回排噪）
 * - 路径 2：语义字符 N-Gram 向量余弦相似度检索（模拟/兼容 Embedding 召回）
 * - 融合层：RRF (Reciprocal Rank Fusion) + 有货库存加权（0 库存降权/过滤）
 */
@Service
public class HybridSearchAgent {
    private static final int VECTOR_DIM = 128;
    private static final double RRF_K = 60.0;

    private final SeckillService seckillService;

    public HybridSearchAgent(SeckillService seckillService) {
        this.seckillService = seckillService;
    }

    public record SearchResult(String strategy, List<ScoredItem> items) {}

    public record ScoredItem(SeckillItem item, double score) {}

    public SearchResult search(String rawQuery, ParsedIntent intent, int topK) {
        List<SeckillItem> allItems = seckillService.listItems();
        List<SeckillItem> inStock = allItems.stream().filter(i -> i.stock() > 0).toList();
        if (inStock.isEmpty()) {
            return new SearchResult("EMPTY", List.of());
        }

        // 1. 业务硬过滤（性别兼容 UNISEX，品类防误召回：搜长裤绝不召回内裤）
        List<SeckillItem> eligible = inStock.stream().filter(item -> isEligible(item, intent)).toList();
        if (eligible.isEmpty()) {
            eligible = inStock;
        }

        // 2. 路径 A：关键词 + 字段权重打分（BM25 风格）
        List<ScoredItem> bm25Ranked = eligible.stream()
                .map(item -> new ScoredItem(item, scoreKeyword(item, rawQuery, intent)))
                .filter(s -> s.score() > 0)
                .sorted(Comparator.comparingDouble(ScoredItem::score).reversed())
                .toList();

        // 3. 路径 B：向量余弦相似度召回
        double[] queryVec = embed(rawQuery + " " + intent.category() + " " + intent.color());
        List<ScoredItem> vecRanked = eligible.stream()
                .map(item -> new ScoredItem(item, cosine(queryVec, embed(docText(item)))))
                .filter(s -> s.score() > 0.08)
                .sorted(Comparator.comparingDouble(ScoredItem::score).reversed())
                .toList();

        // 4. 三级融合与优雅降级
        if (!bm25Ranked.isEmpty() && !vecRanked.isEmpty()) {
            List<ScoredItem> fused = rrfFuse(bm25Ranked, vecRanked, intent, topK);
            return new SearchResult("HYBRID_BM25_VECTOR_RRF", fused);
        }
        if (!bm25Ranked.isEmpty()) {
            return new SearchResult("KEYWORD_FALLBACK", bm25Ranked.stream().limit(topK).toList());
        }
        // 三级兜底：按销量返回热销在售商品
        List<ScoredItem> hot = eligible.stream()
                .sorted(Comparator.comparingInt(SeckillItem::saleCount).reversed())
                .limit(topK)
                .map(i -> new ScoredItem(i, 0.1))
                .toList();
        return new SearchResult("HOT_SALE_FALLBACK", hot);
    }

    private boolean isEligible(SeckillItem item, ParsedIntent intent) {
        // 防误召回经典规则：搜“长裤”绝不能把“内裤”混进来
        if ("长裤".equals(intent.category()) && "内裤".equals(item.category())) {
            return false;
        }
        if (!intent.category().isEmpty() && !item.category().equalsIgnoreCase(intent.category())) {
            return false;
        }
        if (!intent.gender().isEmpty()
                && !"UNISEX".equalsIgnoreCase(item.gender())
                && !intent.gender().equalsIgnoreCase(item.gender())) {
            return false;
        }
        return true;
    }

    private double scoreKeyword(SeckillItem item, String rawQuery, ParsedIntent intent) {
        double score = 0.0;
        String titleLower = item.title().toLowerCase(Locale.ROOT);
        String codeLower = item.spuCode().toLowerCase(Locale.ROOT);
        String tagsLower = item.tags().toLowerCase(Locale.ROOT);
        String descLower = item.description().toLowerCase(Locale.ROOT);

        // Tier 1: 款号/型号精确命中
        if (!intent.modelCode().isEmpty()) {
            String mc = intent.modelCode().toLowerCase(Locale.ROOT);
            if (codeLower.contains(mc) || titleLower.contains(mc)) {
                score += 50.0;
            }
        }
        // Tier 2: 品类 + 性别 + 颜色精准命中
        if (!intent.category().isEmpty() && item.category().equalsIgnoreCase(intent.category())) {
            score += 20.0;
        }
        if (!intent.gender().isEmpty() && item.gender().equalsIgnoreCase(intent.gender())) {
            score += 12.0;
        }
        if (!intent.color().isEmpty() && item.color().contains(intent.color().replace("色", ""))) {
            score += 14.0;
        }
        // Tier 3: 关键词字段加权（标题 > 标签 > 描述）
        for (String kw : intent.keywords()) {
            String k = kw.toLowerCase(Locale.ROOT);
            if (k.length() < 2) {
                continue;
            }
            if (titleLower.contains(k)) score += 8.0;
            if (tagsLower.contains(k)) score += 5.0;
            if (descLower.contains(k)) score += 3.0;
        }
        // 预算软加权（在预算范围内加分，超出大幅扣分）
        if (intent.budgetMax() != null) {
            if (item.seckillPrice().compareTo(intent.budgetMax()) <= 0) {
                score += 10.0;
            } else {
                score -= 15.0;
            }
        }
        return Math.max(0.0, score);
    }

    private List<ScoredItem> rrfFuse(List<ScoredItem> bm25, List<ScoredItem> vec, ParsedIntent intent, int topK) {
        Map<Long, SeckillItem> itemMap = new HashMap<>();
        Map<Long, Double> rrfScores = new HashMap<>();

        for (int i = 0; i < bm25.size(); i++) {
            SeckillItem item = bm25.get(i).item();
            itemMap.put(item.id(), item);
            rrfScores.merge(item.id(), 1.35 / (RRF_K + i + 1), Double::sum);
        }
        for (int i = 0; i < vec.size(); i++) {
            SeckillItem item = vec.get(i).item();
            itemMap.put(item.id(), item);
            rrfScores.merge(item.id(), 1.0 / (RRF_K + i + 1), Double::sum);
        }

        // 若命中预算与精准色系，再叠加小幅业务精排加权
        for (Map.Entry<Long, SeckillItem> e : itemMap.entrySet()) {
            SeckillItem it = e.getValue();
            double bonus = 0.0;
            if (intent.budgetMax() != null && it.seckillPrice().compareTo(intent.budgetMax()) <= 0) {
                bonus += 0.008;
            }
            if (!intent.color().isEmpty() && it.color().contains(intent.color().replace("色", ""))) {
                bonus += 0.006;
            }
            rrfScores.merge(e.getKey(), bonus, Double::sum);
        }

        return rrfScores.entrySet().stream()
                .sorted(Map.Entry.<Long, Double>comparingByValue().reversed())
                .limit(topK)
                .map(e -> new ScoredItem(itemMap.get(e.getKey()), Math.round(e.getValue() * 10000.0) / 10000.0))
                .toList();
    }

    private String docText(SeckillItem i) {
        return i.spuCode() + " " + i.title() + " " + i.brand() + " " + i.category() + " "
                + i.color() + " " + i.tags() + " " + i.description();
    }

    private double[] embed(String text) {
        double[] v = new double[VECTOR_DIM];
        if (text == null || text.isBlank()) {
            return v;
        }
        String norm = text.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        for (int i = 0; i < norm.length(); i++) {
            int h1 = Math.floorMod(norm.charAt(i) * 31, VECTOR_DIM);
            v[h1] += 1.0;
            if (i + 1 < norm.length()) {
                int bi = (norm.charAt(i) * 31 + norm.charAt(i + 1));
                v[Math.floorMod(bi, VECTOR_DIM)] += 1.5;
            }
        }
        double normVal = 0.0;
        for (double x : v) normVal += x * x;
        normVal = Math.sqrt(normVal);
        if (normVal > 0) {
            for (int i = 0; i < v.length; i++) v[i] /= normVal;
        }
        return v;
    }

    private double cosine(double[] a, double[] b) {
        double dot = 0.0;
        for (int i = 0; i < a.length; i++) dot += a[i] * b[i];
        return dot;
    }
}

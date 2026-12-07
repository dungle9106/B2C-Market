package com.marketplace.backend.controller;

import com.marketplace.backend.dto.request.GenerateDescriptionRequest;
import com.marketplace.backend.service.PromoAdvisorService;
import com.marketplace.backend.service.ReviewInsightService;
import com.marketplace.backend.service.SalesAssistantService;
import com.marketplace.backend.service.SellerAIService;
import com.marketplace.backend.service.VisionCategoryService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

// "AI danh cho Seller". Every tool works without an LLM (rules + statistics over the shop's data);
// with app.ai.provider configured the texts are written by the model from the same facts.
// The seller always reviews AI output - nothing is published automatically.
@RestController
@RequestMapping("/api/seller/ai")
@RequiredArgsConstructor
public class SellerAIController {

    private final SellerAIService sellerAIService;
    private final ReviewInsightService reviewInsightService;
    private final SalesAssistantService salesAssistant;
    private final PromoAdvisorService promoAdvisor;
    private final VisionCategoryService visionCategory;
    private final com.marketplace.backend.service.SeoKeywordService seoKeywords;
    private final com.marketplace.backend.service.spec.SpecService specService;
    private final com.marketplace.backend.service.AdCopyService adCopy;

    // body: { name, description, categoryId } -> { specs, fields, source, found }: "AI điền thông số"
    @PostMapping("/extract-specs")
    public ResponseEntity<Map<String, Object>> extractSpecs(@RequestBody Map<String, Object> body) {
        Object cat = body.get("categoryId");
        return ResponseEntity.ok(specService.suggest((String) body.get("name"), (String) body.get("description"),
                cat instanceof Number n ? n.longValue() : null));
    }

    // body: { productId, channel: SOCIAL | SHORT | CHAT } -> { variants: [{ title, body }], source, facts }
    @PostMapping("/ad-copy")
    public ResponseEntity<Map<String, Object>> adCopy(@RequestBody Map<String, Object> body) {
        Object id = body.get("productId");
        if (!(id instanceof Number n)) throw new com.marketplace.backend.exception.ApiException("Chọn sản phẩm", org.springframework.http.HttpStatus.BAD_REQUEST);
        return ResponseEntity.ok(adCopy.generate(n.longValue(), (String) body.get("channel")));
    }

    // "Từ khóa SEO" from real buyer searches: { name, categoryId?, description? } -> { keywords: [{ keyword, searches, inName, inDescription, source }], tips }
    @PostMapping("/seo-keywords")
    public ResponseEntity<Map<String, Object>> seoKeywords(@RequestBody Map<String, Object> body) {
        Object cat = body.get("categoryId");
        return ResponseEntity.ok(seoKeywords.suggest((String) body.get("name"),
                cat == null || cat.toString().isBlank() ? null : Long.valueOf(cat.toString()), (String) body.get("description")));
    }

    // computer vision: { imageUrl } -> { available, items: [{ categoryId, name, path, probability }] } (the seller picks)
    @PostMapping("/category-from-image")
    public ResponseEntity<Map<String, Object>> categoryFromImage(@RequestBody Map<String, String> body) {
        return ResponseEntity.ok(visionCategory.suggest(body.get("imageUrl")));
    }

    // { reply: description draft, titleSuggestion, source: ai | rule }
    @PostMapping("/generate-description")
    public ResponseEntity<Map<String, String>> generateDescription(@Valid @RequestBody GenerateDescriptionRequest req) {
        return ResponseEntity.ok(sellerAIService.describe(req.getProductName(), req.getMaterial(), req.getUsage(), req.getTargetUser(),
                req.getHighlights(), req.getCategoryId(), req.getTone(), req.getVariants()));
    }

    // body: { name, categoryId?, cost? } -> price range of comparable products and a suggested price
    @PostMapping("/price-suggestion")
    public ResponseEntity<Map<String, Object>> priceSuggestion(@RequestBody Map<String, Object> body) {
        Object cat = body.get("categoryId");
        Object cost = body.get("cost");
        return ResponseEntity.ok(sellerAIService.suggestPrice((String) body.get("name"),
                cat instanceof Number n ? n.longValue() : null,
                cost instanceof Number c && c.doubleValue() > 0 ? BigDecimal.valueOf(c.doubleValue()) : null));
    }

    // ?productId=&days=90 : praise / complaint themes of the shop's reviews
    @GetMapping("/review-insights")
    public ResponseEntity<Map<String, Object>> reviewInsights(@RequestParam(required = false) Long productId,
                                                              @RequestParam(required = false) Integer days) {
        return ResponseEntity.ok(reviewInsightService.insights(productId, days));
    }

    // body: { question } -> { answer, period, table?, chart?, suggestions }
    @PostMapping("/ask")
    public ResponseEntity<Map<String, Object>> ask(@RequestBody Map<String, String> body) {
        return ResponseEntity.ok(salesAssistant.ask(body.get("question")));
    }

    @GetMapping("/ask/examples")
    public ResponseEntity<List<String>> examples() {
        return ResponseEntity.ok(salesAssistant.examples());
    }

    // when to run promotions: weekdays, hours, month days, upcoming events, products to discount
    @GetMapping("/promo-timing")
    public ResponseEntity<Map<String, Object>> promoTiming() {
        return ResponseEntity.ok(promoAdvisor.advise());
    }
}

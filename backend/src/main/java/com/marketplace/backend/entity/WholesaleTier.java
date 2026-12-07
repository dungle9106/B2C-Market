package com.marketplace.backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * "Mua nhiều giảm giá" (giá sỉ): from minQty units of the product (all variants together, in one order) the base
 * price becomes price; a variant still adds its extra price. Up to 5 tiers, see ProductService.
 */
@Embeddable
@Data
@NoArgsConstructor
@AllArgsConstructor
public class WholesaleTier {

    @Column(name = "min_qty", nullable = false)
    private Integer minQty;

    @Column(name = "price", nullable = false, precision = 15, scale = 2)
    private BigDecimal price;
}

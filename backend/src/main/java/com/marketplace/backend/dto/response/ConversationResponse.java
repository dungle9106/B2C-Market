package com.marketplace.backend.dto.response;

import com.marketplace.backend.entity.ChatSide;
import com.marketplace.backend.entity.Conversation;
import lombok.Data;

import java.time.LocalDateTime;

@Data
public class ConversationResponse {
    private Long id;
    private Long shopId;
    private String shopName;
    private String shopLogoUrl;
    private boolean shopActive;
    private Long buyerId;
    private String buyerName;
    private String lastMessage;
    private LocalDateTime lastMessageAt;
    private int unread; // for whoever is asking
    private boolean awaitingReply; // the buyer wrote last, nobody from the shop answered yet
    private boolean humanRequested; // the buyer asked for a person
    private boolean aiActive;       // the shop's AI assistant answers in this thread right now
    private boolean aiPaused;       // the shop has the assistant on, but it stays quiet in this thread for now (a person took over)

    public static ConversationResponse from(Conversation c, ChatSide viewer) {
        ConversationResponse r = new ConversationResponse();
        r.setId(c.getId());
        r.setShopId(c.getShop().getId());
        r.setShopName(c.getShop().getName());
        r.setShopLogoUrl(c.getShop().getLogoUrl());
        r.setShopActive(c.getShop().isActive());
        r.setBuyerId(c.getBuyer().getId());
        r.setBuyerName(c.getBuyer().getFullName());
        r.setLastMessage(c.getLastMessage());
        r.setLastMessageAt(c.getLastMessageAt());
        r.setUnread(viewer == ChatSide.BUYER ? c.getBuyerUnread() : c.getShopUnread());
        r.setAwaitingReply(c.isAwaitingReply());
        r.setHumanRequested(c.isHumanRequested());
        r.setAiActive(com.marketplace.backend.service.ShopChatAi.active(c, java.time.LocalDateTime.now()));
        r.setAiPaused(c.getShop().isChatAiEnabled() && c.getAiPausedUntil() != null && c.getAiPausedUntil().isAfter(java.time.LocalDateTime.now()));
        return r;
    }
}

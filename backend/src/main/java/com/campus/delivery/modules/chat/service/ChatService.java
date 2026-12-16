package com.campus.delivery.modules.chat.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.delivery.common.api.ResultCode;
import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.common.security.XssSanitizer;
import com.campus.delivery.modules.chat.entity.ChatGroup;
import com.campus.delivery.modules.chat.entity.ChatGroupMember;
import com.campus.delivery.modules.chat.entity.ChatMessage;
import com.campus.delivery.modules.chat.entity.ChatRead;
import com.campus.delivery.modules.chat.entity.ChatSatisfaction;
import com.campus.delivery.modules.chat.entity.ChatSession;
import com.campus.delivery.modules.chat.mapper.ChatGroupMapper;
import com.campus.delivery.modules.chat.mapper.ChatGroupMemberMapper;
import com.campus.delivery.modules.chat.mapper.ChatMessageMapper;
import com.campus.delivery.modules.chat.mapper.ChatReadMapper;
import com.campus.delivery.modules.chat.mapper.ChatSatisfactionMapper;
import com.campus.delivery.modules.chat.mapper.ChatSessionMapper;
import com.campus.delivery.modules.order.entity.Order;
import com.campus.delivery.modules.order.mapper.OrderMapper;
import com.campus.delivery.modules.delivery.entity.Rider;
import com.campus.delivery.modules.delivery.mapper.RiderMapper;
import com.campus.delivery.modules.shop.entity.Merchant;
import com.campus.delivery.modules.shop.mapper.MerchantMapper;
import com.campus.delivery.modules.shop.entity.Shop;
import com.campus.delivery.modules.shop.mapper.ShopMapper;
import com.campus.delivery.modules.user.entity.SysUser;
import com.campus.delivery.modules.user.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 订单实时聊天服务。
 *
 * <p>一条订单就是一个聊天室，参与者是三方：下单学生、店铺商户、接单骑手。
 * 消息落库（{@code chat_message}），实时投递走 WebSocket，历史消息用于断线补齐。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChatService {

    /** 单条消息最大长度 */
    private static final int MAX_CONTENT_LENGTH = 500;

    /** 一次拉取的历史条数上限 */
    private static final int HISTORY_LIMIT = 100;

    /** 客服会话房间前缀：SUPPORT:{userId}（用户与客服一对一） */
    private static final String SUPPORT_PREFIX = "SUPPORT:";

    /** 群聊房间前缀：GRP:{群ID} */
    private static final String GROUP_PREFIX = "GRP:";

    /** 单群人数上限 */
    private static final int MAX_GROUP_MEMBER = 50;

    /** 未读数缓存：cache:chat:unread:{roomId}:{userId} */
    private static final String CACHE_UNREAD = "cache:chat:unread:";

    /** 最新一条消息缓存：cache:chat:last:{roomId} */
    private static final String CACHE_LAST = "cache:chat:last:";

    private static final Duration CACHE_TTL = Duration.ofMinutes(5);

    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper()
                    .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
                    .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    private final ChatMessageMapper chatMessageMapper;
    private final ChatReadMapper chatReadMapper;
    private final ChatSessionMapper chatSessionMapper;
    private final ChatSatisfactionMapper chatSatisfactionMapper;
    private final OrderMapper orderMapper;
    private final ShopMapper shopMapper;
    private final MerchantMapper merchantMapper;
    private final RiderMapper riderMapper;
    private final SysUserMapper sysUserMapper;
    private final ChatGroupMapper chatGroupMapper;
    private final ChatGroupMemberMapper chatGroupMemberMapper;
    /** 未读数与最新消息缓存；Redis 不可用时自动退化查库 */
    private final StringRedisTemplate redisTemplate;

    // ============================ 客服会话 ============================

    /** 是否客服房间 */
    public boolean isSupportRoom(String roomId) {
        return roomId != null && roomId.startsWith(SUPPORT_PREFIX);
    }

    /** 客服会话房间 ID */
    public String supportRoomId(String userId) {
        if (!StringUtils.hasText(userId)) {
            throw new BusinessException(ResultCode.PARAM_ERROR);
        }
        return SUPPORT_PREFIX + userId;
    }

    /** 客服会话信息：房间ID + 我的评价 */
    public Map<String, Object> supportInfo(String userId) {
        String roomId = supportRoomId(userId);
        ChatSatisfaction rating = chatSatisfactionMapper.selectById(roomId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("roomId", roomId);
        result.put("score", rating == null ? null : rating.getScore());
        result.put("comment", rating == null ? null : rating.getComment());
        return result;
    }

    /** 客服房间对应的用户ID */
    public String supportOwner(String roomId) {
        return isSupportRoom(roomId) ? roomId.substring(SUPPORT_PREFIX.length()) : null;
    }

    /**
     * 管理员端：客服会话列表（按最后一条消息倒序）。
     *
     * <p>只返回有消息的会话，避免把全部用户都列出来。
     */
    public List<Map<String, Object>> supportRooms() {
        List<ChatMessage> rows = chatMessageMapper.selectList(Wrappers.<ChatMessage>lambdaQuery()
                .likeRight(ChatMessage::getOrderId, SUPPORT_PREFIX)
                .orderByDesc(ChatMessage::getCreateTime)
                .last("LIMIT 500"));
        Map<String, ChatMessage> latest = new LinkedHashMap<>();
        for (ChatMessage row : rows) {
            latest.putIfAbsent(row.getOrderId(), row);
        }
        Map<String, ChatSession> sessions = new LinkedHashMap<>();
        chatSessionMapper.selectList(null).forEach(session -> sessions.put(session.getRoomId(), session));
        Map<String, ChatSatisfaction> ratings = new LinkedHashMap<>();
        chatSatisfactionMapper.selectList(null).forEach(rating -> ratings.put(rating.getRoomId(), rating));

        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, ChatMessage> entry : latest.entrySet()) {
            String userId = entry.getKey().substring(SUPPORT_PREFIX.length());
            SysUser user = sysUserMapper.selectById(userId);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("roomId", entry.getKey());
            item.put("userId", userId);
            item.put("username", user == null ? userId : user.getUsername());
            item.put("nickname", user == null ? "" : user.getNickname());
            item.put("lastContent", entry.getValue().getContent());
            item.put("lastTime", entry.getValue().getCreateTime());

            ChatSession session = sessions.get(entry.getKey());
            if (session != null && StringUtils.hasText(session.getAssigneeId())) {
                SysUser assignee = sysUserMapper.selectById(session.getAssigneeId());
                item.put("assigneeId", session.getAssigneeId());
                item.put("assigneeName", assignee == null ? ""
                        : (StringUtils.hasText(assignee.getNickname())
                        ? assignee.getNickname() : assignee.getUsername()));
            }
            ChatSatisfaction rating = ratings.get(entry.getKey());
            item.put("score", rating == null ? null : rating.getScore());
            item.put("comment", rating == null ? null : rating.getComment());
            result.add(item);
        }
        return result;
    }

    /**
     * 聊天室参与者：学生 + 商户 + 骑手（骑手未接单时为空）。
     *
     * <p>只认订单上的三方，管理员与陌生人不在其中——这样即使拿到订单ID也读不到别人聊天。
     */
    public Set<String> participants(String orderId) {
        if (isGroupRoom(orderId)) {
            return groupMembers(orderId);
        }
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BusinessException(ResultCode.NOT_FOUND);
        }
        return participants(order);
    }

    private Set<String> participants(Order order) {
        Set<String> ids = new LinkedHashSet<>();
        if (StringUtils.hasText(order.getUserId())) {
            ids.add(order.getUserId());
        }
        if (StringUtils.hasText(order.getShopId())) {
            Shop shop = shopMapper.selectById(order.getShopId());
            // shop.merchant_id 是 merchant.id，不是 sys_user.id，需要再转一层拿登录账号
            if (shop != null && StringUtils.hasText(shop.getMerchantId())) {
                Merchant merchant = merchantMapper.selectById(shop.getMerchantId());
                if (merchant != null && StringUtils.hasText(merchant.getUserId())) {
                    ids.add(merchant.getUserId());
                }
            }
        }
        if (StringUtils.hasText(order.getRiderId())) {
            // orders.rider_id 同样存的是 rider.id，需要转成 sys_user.id
            Rider rider = riderMapper.selectById(order.getRiderId());
            if (rider != null && StringUtils.hasText(rider.getUserId())) {
                ids.add(rider.getUserId());
            }
        }
        return ids;
    }

    /** 拉取聊天记录（订单会话：仅参与者；客服会话：本人或管理员） */
    public List<ChatMessage> history(String roomId, String userId, String role) {
        return history(roomId, userId, role, null);
    }

    /**
     * 拉取聊天记录，支持断线重连后的增量补齐。
     *
     * <p>{@code afterId} 为客户端已有的最后一条消息 ID，只返回它之后的消息；
     * 为空时返回最近 {@link #HISTORY_LIMIT} 条——先按时间倒序取最新 N 条再翻转成正序，
     * 这样消息总量超过 100 条后不会永远只看到最早那段。
     */
    public List<ChatMessage> history(String roomId, String userId, String role, String afterId) {
        if (!StringUtils.hasText(roomId) || !StringUtils.hasText(userId)) {
            throw new BusinessException(ResultCode.PARAM_ERROR);
        }
        requireAccess(roomId, userId, role);
        LambdaQueryWrapper<ChatMessage> wrapper = Wrappers.<ChatMessage>lambdaQuery()
                .eq(ChatMessage::getOrderId, roomId);
        if (StringUtils.hasText(afterId)) {
            ChatMessage anchor = chatMessageMapper.selectById(afterId);
            if (anchor != null && roomId.equals(anchor.getOrderId())) {
                // 同一毫秒可能有多条，用 >= 再按 ID 去重，避免边界漏消息
                wrapper.ge(ChatMessage::getCreateTime, anchor.getCreateTime());
            }
        }
        List<ChatMessage> list = chatMessageMapper.selectList(wrapper
                .orderByDesc(ChatMessage::getCreateTime)
                .last("LIMIT " + HISTORY_LIMIT));
        Collections.reverse(list);
        if (StringUtils.hasText(afterId)) {
            list.removeIf(m -> afterId.equals(m.getId()));
        }
        markReadStatus(list, roomId);
        return list;
    }

    /**
     * 给消息填充「对方是否已读」。
     *
     * <p>订单会话要求其他参与者全部已读；客服会话只要求任意一个管理员已读
     * （客服可能多人值班，不必等所有人）。
     */
    private void markReadStatus(List<ChatMessage> list, String roomId) {
        if (list == null || list.isEmpty()) {
            return;
        }
        Map<String, LocalDateTime> reads = new LinkedHashMap<>();
        for (ChatRead read : chatReadMapper.selectList(new LambdaQueryWrapper<ChatRead>()
                .eq(ChatRead::getRoomId, roomId))) {
            reads.put(read.getUserId(), read.getLastReadTime());
        }
        Set<String> counterparts = isSupportRoom(roomId) ? supportCounterparts(roomId) : participants(roomId);
        boolean support = isSupportRoom(roomId);
        for (ChatMessage message : list) {
            boolean hasOther = false;
            boolean allRead = true;
            boolean anyRead = false;
            for (String uid : counterparts) {
                if (uid.equals(message.getFromUserId())) {
                    continue;
                }
                hasOther = true;
                LocalDateTime lastRead = reads.get(uid);
                boolean oneRead = lastRead != null && !lastRead.isBefore(message.getCreateTime());
                anyRead = anyRead || oneRead;
                allRead = allRead && oneRead;
            }
            message.setReadByOther(hasOther && (support ? anyRead : allRead));
        }
    }

    /** 客服会话的对方：用户本人 + 全部管理员 */
    private Set<String> supportCounterparts(String roomId) {
        Set<String> ids = new LinkedHashSet<>();
        String owner = supportOwner(roomId);
        if (owner != null) {
            ids.add(owner);
        }
        sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getRole, "ADMIN")
                        .select(SysUser::getId))
                .forEach(user -> ids.add(user.getId()));
        return ids;
    }

    /** 会话访问校验：客服会话允许本人与管理员，订单会话只允许三方参与者 */
    private void requireAccess(String roomId, String userId, String role) {
        // 客服（ADMIN）可以介入任意会话，包括订单群聊
        if ("ADMIN".equalsIgnoreCase(role)) {
            return;
        }
        if (isSupportRoom(roomId)) {
            boolean owner = userId.equals(supportOwner(roomId));
            boolean admin = "ADMIN".equalsIgnoreCase(role);
            if (!owner && !admin) {
                throw new BusinessException(ResultCode.FORBIDDEN);
            }
            return;
        }
        if (!participants(roomId).contains(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
    }

    /** 发送一条文本消息 */
    public ChatMessage send(String orderId, String fromUserId, String fromRole, String content) {
        return send(orderId, fromUserId, fromRole, content, 1);
    }

    /**
     * 发送一条消息：校验参与者身份、长度，落库后返回（投递由调用方负责）。
     *
     * @param msgType 1 文本 / 2 图片（图片时 content 传文件ID）
     */
    public ChatMessage send(String orderId, String fromUserId, String fromRole,
                            String content, Integer msgType) {
        if (!StringUtils.hasText(orderId) || !StringUtils.hasText(fromUserId)
                || !StringUtils.hasText(content)) {
            throw new BusinessException(ResultCode.PARAM_ERROR);
        }
        int type = msgType == null ? 1 : msgType;
        if (type != 1 && type != 2) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "不支持的消息类型");
        }
        String text = XssSanitizer.clean(content.trim());
        if (text.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR);
        }
        if (text.length() > MAX_CONTENT_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(),
                    "消息不能超过 " + MAX_CONTENT_LENGTH + " 字");
        }
        text = maskContact(text);
        checkRate(fromUserId);
        if (isSupportRoom(orderId)) {
            boolean owner = fromUserId.equals(supportOwner(orderId));
            boolean admin = "ADMIN".equalsIgnoreCase(fromRole);
            if (!owner && !admin) {
                throw new BusinessException(ResultCode.FORBIDDEN);
            }
        } else if (!"ADMIN".equalsIgnoreCase(fromRole)
                && !participants(orderId).contains(fromUserId)) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        ChatMessage message = new ChatMessage();
        message.setOrderId(orderId);
        message.setFromUserId(fromUserId);
        message.setFromRole(fromRole == null ? "UNKNOWN" : fromRole);
        message.setFromUserName(senderName(fromUserId, fromRole));
        message.setMsgType(type);
        message.setContent(text);
        message.setCreateTime(LocalDateTime.now());
        chatMessageMapper.insert(message);
        // 新消息让本会话的「最新一条」与各方未读数缓存失效
        evict(CACHE_LAST + orderId);
        if (isSupportRoom(orderId)) {
            // 客服会话不是订单，不能走 participants(orderId) 查订单，否则落库后抛 404
            evict(CACHE_UNREAD + orderId + ":" + supportOwner(orderId));
        } else {
            participants(orderId).forEach(pid -> evict(CACHE_UNREAD + orderId + ":" + pid));
        }
        log.info("聊天消息: orderId={}, from={}({}), type={}, len={}",
                orderId, fromUserId, fromRole, type, text.length());
        return message;
    }

    /** 未读条数（本端暂未使用，留给演示页面角标） */
    public long count(String orderId) {
        if (!StringUtils.hasText(orderId)) {
            return 0L;
        }
        try {
            return chatMessageMapper.selectCount(Wrappers.<ChatMessage>lambdaQuery()
                    .eq(ChatMessage::getOrderId, orderId));
        } catch (Exception e) {
            log.warn("统计聊天条数失败: orderId={}, err={}", orderId, e.getMessage());
            return 0L;
        }
    }

    /** 参与者列表的只读视图，供推送循环使用 */
    public List<String> participantList(String orderId) {
        try {
            return List.copyOf(participants(orderId));
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    /** 业务事件系统消息（下单、接单、配送…）：msgType=3，不算未读 */
    public ChatMessage systemMessage(String roomId, String content) {
        if (!StringUtils.hasText(roomId) || !StringUtils.hasText(content)) {
            return null;
        }
        ChatMessage message = new ChatMessage();
        message.setOrderId(roomId);
        message.setFromUserId("SYSTEM");
        message.setFromRole("SYSTEM");
        message.setFromUserName("系统");
        message.setMsgType(3);
        message.setContent(content.trim());
        message.setCreateTime(LocalDateTime.now());
        chatMessageMapper.insert(message);
        evict(CACHE_LAST + roomId);
        return message;
    }

    /**
     * 管理端：最近订单群聊（含进行中 / 已完成 / 已取消），客服从这里挑单介入。
     *
     * <p>按 orders 表出列表，没发过消息的订单也在——客服可以主动进任何订单的群聊。
     * 最后一条消息取该房间最新一条 chat_message，介入状态取 chat_session。
     */
    public List<Map<String, Object>> recentOrderRooms() {
        List<Order> orders = orderMapper.selectList(Wrappers.<Order>lambdaQuery()
                .orderByDesc(Order::getCreateTime)
                .last("LIMIT 50"));
        if (orders.isEmpty()) {
            return new ArrayList<>();
        }
        List<String> roomIds = new ArrayList<>();
        orders.forEach(order -> roomIds.add(order.getId()));
        Map<String, ChatMessage> lastMap = new LinkedHashMap<>();
        chatMessageMapper.selectList(Wrappers.<ChatMessage>lambdaQuery()
                        .in(ChatMessage::getOrderId, roomIds)
                        .orderByDesc(ChatMessage::getCreateTime))
                .forEach(message -> lastMap.putIfAbsent(message.getOrderId(), message));
        Map<String, ChatSession> sessions = new LinkedHashMap<>();
        chatSessionMapper.selectList(Wrappers.<ChatSession>lambdaQuery()
                        .in(ChatSession::getRoomId, roomIds))
                .forEach(session -> sessions.put(session.getRoomId(), session));

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Order order : orders) {
            ChatMessage last = lastMap.get(order.getId());
            ChatSession session = sessions.get(order.getId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("roomId", order.getId());
            row.put("orderNo", order.getOrderNo());
            row.put("statusDesc", com.campus.delivery.common.enums.OrderStatus
                    .of(order.getOrderStatus()).getDesc());
            row.put("lastContent", last == null ? "暂无消息"
                    : (last.getMsgType() != null && last.getMsgType() == 2 ? "[图片]" : last.getContent()));
            row.put("lastTime", last == null ? order.getCreateTime() : last.getCreateTime());
            row.put("supportState", supportState(session));
            row.put("assigneeName", session == null || !StringUtils.hasText(session.getAssigneeId())
                    ? null : userName(session.getAssigneeId()));
            rows.add(row);
        }
        // 待介入的排最前面，其余仍按订单创建时间倒序（sort 稳定，不会打乱顺序）
        rows.sort(Comparator.comparing(row -> "WAITING".equals(row.get("supportState")) ? 0 : 1));
        return rows;
    }

    /** 客服介入状态：没有会话 = NONE，等客服 = WAITING，已有人接手 = SERVING，已结案 = CLOSED */
    private String supportState(ChatSession session) {
        if (session == null) {
            return "NONE";
        }
        if (session.getStatus() != null && session.getStatus() == 1) {
            return "CLOSED";
        }
        return StringUtils.hasText(session.getAssigneeId()) ? "SERVING" : "WAITING";
    }

    /** 当前介入订单群聊的客服（没有则 null），推送消息时也给他发一份 */
    public String sessionAssignee(String roomId) {
        if (!StringUtils.hasText(roomId) || isSupportRoom(roomId) || isGroupRoom(roomId)) {
            return null;
        }
        ChatSession session = chatSessionMapper.selectById(roomId);
        if (session == null || !StringUtils.hasText(session.getAssigneeId())
                || (session.getStatus() != null && session.getStatus() == 1)) {
            return null;
        }
        return session.getAssigneeId();
    }

    /** 同一人在 60 秒内的发言上限，防刷屏 */
    private static final int RATE_LIMIT_PER_MINUTE = 30;
    private static final String RATE_KEY = "cache:chat:rate:";

    /** 发送限流：Redis 计数 60 秒窗口；Redis 不可用时放行，不阻断聊天 */
    private void checkRate(String userId) {
        try {
            String key = RATE_KEY + userId;
            Long count = redisTemplate.opsForValue().increment(key);
            if (count != null && count == 1L) {
                redisTemplate.expire(key, Duration.ofMinutes(1));
            }
            if (count != null && count > RATE_LIMIT_PER_MINUTE) {
                throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "发得太快啦，歇一歇再发");
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.debug("聊天限流检查失败，放行: {}", e.getMessage());
        }
    }

    /** 发送人显示名快照：昵称 > 用户名，系统消息固定「系统」 */
    private String senderName(String userId, String role) {
        if ("SYSTEM".equalsIgnoreCase(role)) {
            return "系统";
        }
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) {
            return StringUtils.hasText(role) ? role : "";
        }
        return StringUtils.hasText(user.getNickname()) ? user.getNickname() : user.getUsername();
    }

    /** 用户展示名：优先昵称，取不到兜底「客服」 */
    private String userName(String userId) {
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) {
            return "客服";
        }
        return StringUtils.hasText(user.getNickname()) ? user.getNickname() : user.getUsername();
    }

    /** 顾客 / 商家 / 骑手 申请客服介入：房间登记为待介入，并往群里发一条系统提示 */
    @Transactional(rollbackFor = Exception.class)
    public ChatMessage requestSupport(String roomId, String userId, String role) {
        if (!StringUtils.hasText(roomId) || isSupportRoom(roomId) || isGroupRoom(roomId)) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "只有订单群聊支持申请客服介入");
        }
        requireAccess(roomId, userId, role);
        ChatSession session = chatSessionMapper.selectById(roomId);
        if (session == null) {
            session = new ChatSession();
            session.setRoomId(roomId);
            session.setStatus(0);
            session.setUpdateTime(LocalDateTime.now());
            chatSessionMapper.insert(session);
        } else if (session.getStatus() != null && session.getStatus() == 1) {
            // 上一轮已经结案，重新排队等客服
            session.setStatus(0);
            session.setAssigneeId(null);
            session.setUpdateTime(LocalDateTime.now());
            chatSessionMapper.updateById(session);
        }
        String who = switch (role == null ? "" : role.toUpperCase()) {
            case "MERCHANT" -> "商家";
            case "RIDER" -> "骑手";
            default -> "顾客";
        };
        return systemMessage(roomId, "【客服介入】" + who + "申请客服介入，客服将尽快进群处理");
    }

    /** 客服介入订单群聊：登记负责人，并往群里发一条「客服 XX 已介入」 */
    @Transactional(rollbackFor = Exception.class)
    public ChatMessage intervene(String roomId, String adminId) {
        if (!StringUtils.hasText(roomId) || isSupportRoom(roomId) || isGroupRoom(roomId)
                || orderMapper.selectById(roomId) == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "只有订单群聊支持客服介入");
        }
        ChatSession session = chatSessionMapper.selectById(roomId);
        if (session == null) {
            session = new ChatSession();
            session.setRoomId(roomId);
            session.setStatus(0);
            session.setAssigneeId(adminId);
            session.setUpdateTime(LocalDateTime.now());
            chatSessionMapper.insert(session);
        } else {
            session.setStatus(0);
            session.setAssigneeId(adminId);
            session.setUpdateTime(LocalDateTime.now());
            chatSessionMapper.updateById(session);
        }
        return systemMessage(roomId, "客服 " + userName(adminId) + " 已介入本群聊");
    }

    /** 隐私保护：聊天里的手机号打码，避免绕过平台私下联系 */
    private static final java.util.regex.Pattern PHONE_MASK =
            java.util.regex.Pattern.compile("(?<!\\d)(1[3-9]\\d{9})(?!\\d)");

    private String maskContact(String text) {
        if (!StringUtils.hasText(text)) {
            return text;
        }
        return PHONE_MASK.matcher(text).replaceAll(
                m -> m.group(1).substring(0, 3) + "****" + m.group(1).substring(7));
    }

    // ============================ 未读数 ============================

    /**
     * 单会话未读数：排除自己发的消息。
     *
     * <p>先读 Redis（TTL 5 分钟），发消息与标记已读时主动清掉相关键，
     * 这样导航角标反复轮询不会每次都 count 一次消息表。
     */
    public long unread(String roomId, String userId) {
        if (!StringUtils.hasText(roomId) || !StringUtils.hasText(userId)) {
            return 0L;
        }
        String key = CACHE_UNREAD + roomId + ":" + userId;
        try {
            String cached = redisTemplate.opsForValue().get(key);
            if (cached != null) {
                return Long.parseLong(cached);
            }
        } catch (Exception e) {
            log.debug("读未读缓存失败: roomId={}, err={}", roomId, e.getMessage());
        }
        long count = countUnread(roomId, userId);
        try {
            redisTemplate.opsForValue().set(key, String.valueOf(count), CACHE_TTL);
        } catch (Exception e) {
            log.debug("写未读缓存失败: roomId={}, err={}", roomId, e.getMessage());
        }
        return count;
    }

    private long countUnread(String roomId, String userId) {
        ChatRead read = chatReadMapper.selectOne(new LambdaQueryWrapper<ChatRead>()
                .eq(ChatRead::getUserId, userId)
                .eq(ChatRead::getRoomId, roomId));
        LambdaQueryWrapper<ChatMessage> query = new LambdaQueryWrapper<ChatMessage>()
                .eq(ChatMessage::getOrderId, roomId)
                .ne(ChatMessage::getFromUserId, userId)
                .ne(ChatMessage::getFromRole, "SYSTEM");
        if (read != null && read.getLastReadTime() != null) {
            query.gt(ChatMessage::getCreateTime, read.getLastReadTime());
        }
        Long count = chatMessageMapper.selectCount(query);
        return count == null ? 0L : count;
    }

    /** 标记某会话已读（没有记录就新建） */
    @Transactional(rollbackFor = Exception.class)
    public void markRead(String roomId, String userId) {
        if (!StringUtils.hasText(roomId) || !StringUtils.hasText(userId)) {
            return;
        }
        ChatRead read = chatReadMapper.selectOne(new LambdaQueryWrapper<ChatRead>()
                .eq(ChatRead::getUserId, userId)
                .eq(ChatRead::getRoomId, roomId));
        if (read == null) {
            read = new ChatRead();
            read.setUserId(userId);
            read.setRoomId(roomId);
            read.setLastReadTime(LocalDateTime.now());
            chatReadMapper.insert(read);
        } else {
            read.setLastReadTime(LocalDateTime.now());
            chatReadMapper.updateById(read);
        }
        // 已读后未读数归零，缓存直接失效，别等 TTL
        evict(CACHE_UNREAD + roomId + ":" + userId);
    }

    /**
     * 撤回消息：只能撤回自己发的、2 分钟内、未撤回的消息。
     *
     * <p>内容清空但保留记录，前端按占位「撤回了一条消息」展示。
     */
    @Transactional(rollbackFor = Exception.class)
    public ChatMessage recall(String roomId, String messageId, String userId) {
        ChatMessage message = chatMessageMapper.selectById(messageId);
        if (message == null || !roomId.equals(message.getOrderId())) {
            throw new BusinessException(ResultCode.NOT_FOUND);
        }
        if (!userId.equals(message.getFromUserId())) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        if (Integer.valueOf(1).equals(message.getRecalled())) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "消息已撤回");
        }
        if (message.getCreateTime() != null
                && message.getCreateTime().isBefore(LocalDateTime.now().minusMinutes(2))) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "超过 2 分钟，不能撤回");
        }
        message.setRecalled(1);
        message.setContent("");
        chatMessageMapper.updateById(message);
        return message;
    }

    /**
     * 转接客服会话，并写一条系统消息（推送由调用方负责）。
     */
    @Transactional(rollbackFor = Exception.class)
    public ChatMessage transfer(String roomId, String toUserId, String operatorId) {
        if (!isSupportRoom(roomId)) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "只有客服会话支持转接");
        }
        SysUser target = sysUserMapper.selectById(toUserId);
        if (target == null || !"ADMIN".equalsIgnoreCase(target.getRole())) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "只能转接给管理员");
        }
        ChatSession session = chatSessionMapper.selectById(roomId);
        if (session == null) {
            session = new ChatSession();
            session.setRoomId(roomId);
            session.setAssigneeId(toUserId);
            session.setStatus(0);
            chatSessionMapper.insert(session);
        } else {
            session.setAssigneeId(toUserId);
            chatSessionMapper.updateById(session);
        }

        ChatMessage system = new ChatMessage();
        system.setOrderId(roomId);
        system.setFromUserId(operatorId);
        system.setFromRole("ADMIN");
        system.setMsgType(1);
        system.setContent("会话已转接给 "
                + (StringUtils.hasText(target.getNickname()) ? target.getNickname() : target.getUsername()));
        system.setCreateTime(LocalDateTime.now());
        chatMessageMapper.insert(system);
        return system;
    }

    /** 满意度评价：每个客服会话一次，仅会话所属用户可评价 */
    @Transactional(rollbackFor = Exception.class)
    public void rate(String roomId, String userId, Integer score, String comment) {
        if (!isSupportRoom(roomId) || !userId.equals(supportOwner(roomId))) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        if (score == null || score < 1 || score > 5) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "评分必须是 1-5 星");
        }
        if (chatSatisfactionMapper.selectById(roomId) != null) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "该会话已评价");
        }
        ChatSatisfaction row = new ChatSatisfaction();
        row.setRoomId(roomId);
        row.setUserId(userId);
        row.setScore(score);
        row.setComment(StringUtils.hasText(comment) ? comment.trim() : null);
        chatSatisfactionMapper.insert(row);
    }

    /**
     * 未读汇总：{@code total} 总数 + {@code rooms} 每个会话的未读数。
     *
     * <p>候选会话按角色决定：学生看自己的订单，商户看本店订单，
     * 骑手看自己接的单，管理员看全部客服会话；客服会话所有人都有。
     */
    public Map<String, Object> unreadSummary(String userId, String role) {
        Map<String, Long> rooms = new LinkedHashMap<>();
        if (StringUtils.hasText(userId)) {
            for (String roomId : candidateRooms(userId, role)) {
                long count = unread(roomId, userId);
                if (count > 0) {
                    rooms.put(roomId, count);
                }
            }
        }
        long total = rooms.values().stream().mapToLong(Long::longValue).sum();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("rooms", rooms);
        return result;
    }

    private Set<String> candidateRooms(String userId, String role) {
        Set<String> rooms = new LinkedHashSet<>();
        rooms.add(SUPPORT_PREFIX + userId);
        rooms.addAll(myGroupRoomIds(userId));
        String current = role == null ? "" : role.toUpperCase();
        if ("STUDENT".equals(current)) {
            orderMapper.selectList(new LambdaQueryWrapper<Order>()
                            .eq(Order::getUserId, userId)
                            .select(Order::getId)
                            .last("LIMIT 200"))
                    .forEach(order -> rooms.add(order.getId()));
        } else if ("MERCHANT".equals(current)) {
            Merchant merchant = merchantMapper.selectOne(new LambdaQueryWrapper<Merchant>()
                    .eq(Merchant::getUserId, userId)
                    .last("LIMIT 1"));
            if (merchant != null) {
                List<Shop> shops = shopMapper.selectList(new LambdaQueryWrapper<Shop>()
                        .eq(Shop::getMerchantId, merchant.getId())
                        .select(Shop::getId));
                for (Shop shop : shops) {
                    orderMapper.selectList(new LambdaQueryWrapper<Order>()
                                    .eq(Order::getShopId, shop.getId())
                                    .select(Order::getId)
                                    .last("LIMIT 200"))
                            .forEach(order -> rooms.add(order.getId()));
                }
            }
        } else if ("RIDER".equals(current)) {
            Rider rider = riderMapper.selectOne(new LambdaQueryWrapper<Rider>()
                    .eq(Rider::getUserId, userId)
                    .last("LIMIT 1"));
            if (rider != null) {
                orderMapper.selectList(new LambdaQueryWrapper<Order>()
                                .eq(Order::getRiderId, rider.getId())
                                .select(Order::getId)
                                .last("LIMIT 200"))
                        .forEach(order -> rooms.add(order.getId()));
            }
        } else if ("ADMIN".equals(current)) {
            chatMessageMapper.selectList(new LambdaQueryWrapper<ChatMessage>()
                            .likeRight(ChatMessage::getOrderId, SUPPORT_PREFIX)
                            .select(ChatMessage::getOrderId)
                            .last("LIMIT 500"))
                    .forEach(message -> rooms.add(message.getOrderId()));
        }
        return rooms;
    }

    // ============================ 群聊 ============================

    /** 是否群聊房间 */
    public boolean isGroupRoom(String roomId) {
        return roomId != null && roomId.startsWith(GROUP_PREFIX);
    }

    private String groupRoomId(String groupId) {
        return GROUP_PREFIX + groupId;
    }

    /** 群成员（sys_user.id 集合），非成员拿不到任何内容 */
    public Set<String> groupMembers(String roomId) {
        if (!isGroupRoom(roomId)) {
            return Collections.emptySet();
        }
        String groupId = roomId.substring(GROUP_PREFIX.length());
        Set<String> ids = new LinkedHashSet<>();
        chatGroupMemberMapper.selectList(new LambdaQueryWrapper<ChatGroupMember>()
                        .eq(ChatGroupMember::getGroupId, groupId))
                .forEach(member -> ids.add(member.getUserId()));
        return ids;
    }

    /** 我加入的群房间（最多 100 个） */
    private List<String> myGroupRoomIds(String userId) {
        if (!StringUtils.hasText(userId)) {
            return Collections.emptyList();
        }
        List<String> rooms = new ArrayList<>();
        chatGroupMemberMapper.selectList(new LambdaQueryWrapper<ChatGroupMember>()
                        .eq(ChatGroupMember::getUserId, userId)
                        .orderByDesc(ChatGroupMember::getJoinTime)
                        .last("LIMIT 100"))
                .forEach(member -> rooms.add(groupRoomId(member.getGroupId())));
        return rooms;
    }

    /** 我的群列表：群名、成员数、最后一条消息、未读数（未读走 Redis 缓存） */
    public List<Map<String, Object>> myGroups(String userId) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (String roomId : myGroupRoomIds(userId)) {
            ChatGroup group = chatGroupMapper.selectById(roomId.substring(GROUP_PREFIX.length()));
            if (group == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("roomId", roomId);
            item.put("name", group.getName());
            item.put("ownerId", group.getOwnerId());
            item.put("memberCount", groupMembers(roomId).size());
            ChatMessage last = lastMessage(roomId);
            item.put("lastContent", last == null ? "" : last.getContent());
            item.put("lastTime", last == null ? null : last.getCreateTime());
            item.put("unread", unread(roomId, userId));
            result.add(item);
        }
        result.sort(Comparator.comparing(
                (Map<String, Object> m) -> (LocalDateTime) m.get("lastTime"),
                Comparator.nullsLast(Comparator.reverseOrder())));
        return result;
    }

    /** 群详情：群名 + 成员昵称 */
    public Map<String, Object> groupDetail(String roomId, String userId) {
        requireAccess(roomId, userId, null);
        ChatGroup group = chatGroupMapper.selectById(roomId.substring(GROUP_PREFIX.length()));
        if (group == null) {
            throw new BusinessException(ResultCode.NOT_FOUND);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("roomId", roomId);
        result.put("name", group.getName());
        result.put("ownerId", group.getOwnerId());
        List<Map<String, Object>> members = new ArrayList<>();
        for (String memberId : groupMembers(roomId)) {
            SysUser user = sysUserMapper.selectById(memberId);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("userId", memberId);
            m.put("name", user == null ? memberId
                    : (StringUtils.hasText(user.getNickname()) ? user.getNickname() : user.getUsername()));
            m.put("role", user == null ? "" : user.getRole());
            members.add(m);
        }
        result.put("members", members);
        return result;
    }

    /** 建群候选人（除去自己，最多 100 个，可按账号/昵称搜） */
    public List<Map<String, Object>> groupCandidates(String userId, String keyword) {
        LambdaQueryWrapper<SysUser> wrapper = new LambdaQueryWrapper<SysUser>()
                .ne(SysUser::getId, userId);
        if (StringUtils.hasText(keyword)) {
            wrapper.and(w -> w.like(SysUser::getUsername, keyword)
                    .or().like(SysUser::getNickname, keyword));
        }
        wrapper.last("LIMIT 100");
        List<Map<String, Object>> result = new ArrayList<>();
        for (SysUser user : sysUserMapper.selectList(wrapper)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("userId", user.getId());
            item.put("username", user.getUsername());
            item.put("nickname", user.getNickname());
            item.put("role", user.getRole());
            result.add(item);
        }
        return result;
    }

    /** 建群：创建者自动入群，成员去重，最多 50 人 */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> createGroup(String ownerId, String name, List<String> memberIds) {
        if (!StringUtils.hasText(ownerId) || !StringUtils.hasText(name)) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "群名不能为空");
        }
        String groupName = name.trim();
        if (groupName.length() > 32) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "群名不能超过 32 字");
        }
        ChatGroup group = new ChatGroup();
        group.setName(groupName);
        group.setOwnerId(ownerId);
        group.setCreateTime(LocalDateTime.now());
        chatGroupMapper.insert(group);

        java.util.Collection<String> members = new LinkedHashSet<>();
        members.add(ownerId);
        if (memberIds != null) {
            memberIds.stream().filter(StringUtils::hasText).forEach(members::add);
        }
        if (members.size() > MAX_GROUP_MEMBER) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(),
                    "群成员不能超过 " + MAX_GROUP_MEMBER + " 人");
        }
        addMembersToGroup(group.getId(), members);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("roomId", groupRoomId(group.getId()));
        result.put("name", group.getName());
        return result;
    }

    /** 拉人进群：成员都能拉，总人数不超过上限 */
    @Transactional(rollbackFor = Exception.class)
    public void addMembers(String roomId, String operatorId, List<String> userIds) {
        if (!isGroupRoom(roomId) || userIds == null || userIds.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR);
        }
        requireAccess(roomId, operatorId, null);
        Set<String> current = groupMembers(roomId);
        Set<String> incoming = new LinkedHashSet<>();
        userIds.stream().filter(StringUtils::hasText).forEach(incoming::add);
        incoming.removeAll(current);
        if (current.size() + incoming.size() > MAX_GROUP_MEMBER) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(),
                    "群成员不能超过 " + MAX_GROUP_MEMBER + " 人");
        }
        addMembersToGroup(roomId.substring(GROUP_PREFIX.length()), incoming);
    }

    /** 退群：群主退群则把群主转给最早入群的成员，最后一人退出即解散 */
    @Transactional(rollbackFor = Exception.class)
    public void leaveGroup(String roomId, String userId) {
        if (!isGroupRoom(roomId) || !StringUtils.hasText(userId)) {
            throw new BusinessException(ResultCode.PARAM_ERROR);
        }
        String groupId = roomId.substring(GROUP_PREFIX.length());
        ChatGroup group = chatGroupMapper.selectById(groupId);
        if (group == null) {
            throw new BusinessException(ResultCode.NOT_FOUND);
        }
        if (!groupMembers(roomId).contains(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        chatGroupMemberMapper.delete(new LambdaQueryWrapper<ChatGroupMember>()
                .eq(ChatGroupMember::getGroupId, groupId)
                .eq(ChatGroupMember::getUserId, userId));
        List<ChatGroupMember> remain = chatGroupMemberMapper.selectList(
                new LambdaQueryWrapper<ChatGroupMember>()
                        .eq(ChatGroupMember::getGroupId, groupId)
                        .orderByAsc(ChatGroupMember::getJoinTime));
        if (remain.isEmpty()) {
            chatGroupMapper.deleteById(groupId);
            return;
        }
        if (userId.equals(group.getOwnerId())) {
            group.setOwnerId(remain.get(0).getUserId());
            chatGroupMapper.updateById(group);
        }
    }

    private void addMembersToGroup(String groupId, java.util.Collection<String> userIds) {
        for (String userId : userIds) {
            Long exists = chatGroupMemberMapper.selectCount(new LambdaQueryWrapper<ChatGroupMember>()
                    .eq(ChatGroupMember::getGroupId, groupId)
                    .eq(ChatGroupMember::getUserId, userId));
            if (exists != null && exists > 0) {
                continue;
            }
            SysUser user = sysUserMapper.selectById(userId);
            ChatGroupMember member = new ChatGroupMember();
            member.setGroupId(groupId);
            member.setUserId(userId);
            member.setRole(user == null ? "" : user.getRole());
            member.setJoinTime(LocalDateTime.now());
            chatGroupMemberMapper.insert(member);
        }
    }

    /** 会话最后一条消息：先读 Redis（空串代表「确实没有消息」），失败退化查库 */
    private ChatMessage lastMessage(String roomId) {
        String key = CACHE_LAST + roomId;
        try {
            String cached = redisTemplate.opsForValue().get(key);
            if (cached != null) {
                return cached.isEmpty() ? null : MAPPER.readValue(cached, ChatMessage.class);
            }
        } catch (Exception e) {
            log.debug("读最新消息缓存失败: roomId={}, err={}", roomId, e.getMessage());
        }
        ChatMessage last = chatMessageMapper.selectOne(new LambdaQueryWrapper<ChatMessage>()
                .eq(ChatMessage::getOrderId, roomId)
                .orderByDesc(ChatMessage::getCreateTime)
                .last("LIMIT 1"));
        try {
            redisTemplate.opsForValue().set(key, last == null ? "" : MAPPER.writeValueAsString(last), CACHE_TTL);
        } catch (Exception e) {
            log.debug("写最新消息缓存失败: roomId={}, err={}", roomId, e.getMessage());
        }
        return last;
    }

    /** 删除缓存键（Redis 不可用时忽略，读取侧会自动退化查库） */
    private void evict(String key) {
        try {
            redisTemplate.delete(key);
        } catch (Exception e) {
            log.debug("删缓存失败: key={}, err={}", key, e.getMessage());
        }
    }
}

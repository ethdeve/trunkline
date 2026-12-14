/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.router.capability;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 画像新增/整条更新请求体（v2.0 管理侧载体）。
 *
 * <p><b>不含 source 字段</b>——source 由服务端裁决（PUT 一律 persisted、seed 补种 builtin），
 * 防客户端绕过 REST 直接写 source=probe。</p>
 *
 * @author Trunkline Team
 */
@Data
public class ProfileUpsertRequest {

    private String canonicalId;
    private String modelId;
    private String vendor;
    private String serviceType;
    private List<String> aliases = new ArrayList<>();
    private ModelCapabilityProfile.Strengths strengths = new ModelCapabilityProfile.Strengths();
    private List<String> useCases = new ArrayList<>();
    private String functionCall;
    private String contextWindow;
    private String multimodal;
    private Boolean streaming = true;
    private String cost;
    private String latency;
    private String description;
    /** 乐观锁版本；新增时忽略，更新时必须是读到的当前值。 */
    private Long version;
    /** 变更原因（审计追溯）。 */
    private String reason;
}

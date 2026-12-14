/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.router.capability;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 画像管理端只读视图（v2.0 管理侧载体）：领域模型字段 + 管理元数据。
 *
 * @author Trunkline Team
 */
@Data
public class ProfileAdminView {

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
    private Boolean streaming;
    private String cost;
    private String latency;
    private String description;
    private String source;
    private String reason;
    private Long version;
    private Boolean enabled;
    private LocalDateTime updatedAt;
}

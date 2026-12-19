/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.unreal.modelrouter.billing.price.dto.OssModelPriceDTO;
import org.unreal.modelrouter.billing.price.dto.OssModelPriceUpsertRequest;
import org.unreal.modelrouter.common.controller.response.RouterResponse;

import java.security.Principal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * OSS 价表控制器测试（V21）：契约对齐、四端点、互斥装配条件、操作人来源。
 *
 * @author Trunkline Team
 */
class OssModelPriceControllerTest {

    private OssModelPriceService service;
    private OssModelPriceController controller;

    @BeforeEach
    void setUp() {
        service = mock(OssModelPriceService.class);
        controller = new OssModelPriceController(service);
    }

    @Test
    @DisplayName("路由契约：类级 /api/config/prices + catalog/GET/PUT/DELETE 四端点齐全")
    void routeContract() throws Exception {
        final RequestMapping mapping = OssModelPriceController.class.getAnnotation(RequestMapping.class);
        assertNotNull(mapping);
        assertEquals("/api/config/prices", mapping.value()[0]);
        assertTrue(OssModelPriceController.class.getMethod("catalog").isAnnotationPresent(GetMapping.class));
        assertTrue(OssModelPriceController.class.getMethod("list").isAnnotationPresent(GetMapping.class));
        assertTrue(OssModelPriceController.class.getMethod("upsert", String.class,
                OssModelPriceUpsertRequest.class, Principal.class).isAnnotationPresent(PutMapping.class));
        assertTrue(OssModelPriceController.class.getMethod("delete", String.class, Principal.class)
                .isAnnotationPresent(DeleteMapping.class));
    }

    @Test
    @DisplayName("互斥装配：Controller 走组件扫描 + 类级 billing=false/matchIfMissing（与企业 billing=true 互补）")
    void mutuallyExclusiveCondition() {
        assertNotNull(OssModelPriceController.class.getAnnotation(
                org.springframework.web.bind.annotation.RestController.class),
                "必须走组件扫描（@RestController），否则 @ConditionalOnBean 在自动配置阶段早于组件扫描导致生产漏注册");
        final ConditionalOnProperty condition =
                OssModelPriceController.class.getAnnotation(ConditionalOnProperty.class);
        assertNotNull(condition);
        assertEquals("trunkline.license.feature", condition.prefix());
        assertEquals("billing", condition.name()[0]);
        assertEquals("false", condition.havingValue());
        assertTrue(condition.matchIfMissing());
    }

    @Test
    @DisplayName("catalog/list 返回 RouterResponse.success 包裹")
    void readEndpoints() {
        when(service.catalog()).thenReturn(List.of());
        when(service.listAll()).thenReturn(List.of());
        final var cat = controller.catalog();
        assertEquals(200, cat.getStatusCode().value());
        assertTrue(cat.getBody().isSuccess());
        assertTrue(controller.list().getBody().isSuccess());
    }

    @Test
    @DisplayName("upsert/delete 操作人取 Principal 名，缺失回落 system")
    void operatorFromPrincipal() {
        final Principal principal = () -> "admin1";
        final OssModelPriceDTO dto = OssModelPriceDTO.builder().modelName("m1").build();
        when(service.upsert("m1", null, "admin1")).thenReturn(dto);
        assertTrue(controller.upsert("m1", null, principal).getBody().isSuccess());
        verify(service).upsert("m1", null, "admin1");

        controller.delete("m1", null);
        verify(service).delete("m1", "system");
    }
}

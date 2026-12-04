package com.gathin.tvlock.core;

/**
 * 【P1 公共内核】家长动态口令规则（纯 Java，零 Android 依赖，可在 JVM 上直接单测）。
 *
 * <p>手机端 {@code GuardState.reverseSum} 与电视端 {@code GateState.reverseSum}
 * 原先各存一份逐字相同的实现，是「补丁加补丁」的典型重复源。本类把它收敛为
 * 单一真相源；两端保留同名包级方法做 facade（方法体仅一行委托），调用点不动、
 * 门禁锚点不动，但算法只有一处。
 *
 * <p>接入方式：两端 app/build.gradle 用
 * {@code sourceSets.main.java.srcDirs += ['../../shared/core-domain/src/main/java']}
 * 直接吃本目录，三工程仍各自独立构建、独立出包（见 docs/73 §4.1）。
 */
public final class PinRules {
    private PinRules() {
    }

    /**
     * 24 小时制「小时 + 分钟」之和，把和的数字倒过来输入。
     *
     * <p>保留前导零，与家长交付卡、知识库、电视端口径完全一致：
     * <ul>
     *   <li>16:34 → 50 → "05"</li>
     *   <li>07:42 → 49 → "94"</li>
     *   <li>00:09 → 9 → "9"</li>
     * </ul>
     * 前导零的「按不按都算」歧义由各端的候选生成器（pinCandidates / pinExact）
     * 在**接受输入时**消除，规则本身不改写。
     */
    public static String reverseSum(int hour, int minute) {
        String s = String.valueOf(hour + minute);
        return new StringBuilder(s).reverse().toString();
    }
}

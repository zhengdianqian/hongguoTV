// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import okhttp3.Dns

/**
 * 组合本地固定国内 DNS 与上游网络出口偏好。
 *
 * 先由 [PinnedDns] 解析 A 记录（本地开关开启时），再交由 [EgressPreference] 按
 * 出口协议偏好过滤。两项设置均为运行时动态读取，切换后新建连接立即生效；
 * 任一解析失败仍按各自策略回退系统解析，不让 DNS 优化成为播放失败原因。
 */
object DnsPolicy {
    val dns: Dns = EgressPreference.wrap(PinnedDns)
}

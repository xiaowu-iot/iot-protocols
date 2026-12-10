/**
 * HJ 212 污染物在线监控（监测）系统数据传输标准，支持 2005、2017、2025 三版：
 * 报文解析和组包（{@link io.github.xiaowuiot.protocol.hj212.Hj212Format}）、命令表与应答规则
 * （{@link io.github.xiaowuiot.protocol.hj212.Hj212Commands}）、2025 版 SM4 加密（{@link io.github.xiaowuiot.protocol.hj212.Hj212Crypto}）、
 * 分包（{@link io.github.xiaowuiot.protocol.hj212.Hj212Split}）、数据标记（{@link io.github.xiaowuiot.protocol.hj212.Hj212Flags}）、
 * 编码字典（{@link io.github.xiaowuiot.protocol.hj212.Hj212Factors}）和版本识别（{@link io.github.xiaowuiot.protocol.hj212.Hj212Versions}）。
 * 接入服务、命令下发、联网激活在 server 子包。
 */
package io.github.xiaowuiot.protocol.hj212;

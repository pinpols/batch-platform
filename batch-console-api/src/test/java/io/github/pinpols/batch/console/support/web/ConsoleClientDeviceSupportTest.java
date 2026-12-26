package io.github.pinpols.batch.console.support.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("客户端设备名与登录审计摘要解析")
class ConsoleClientDeviceSupportTest {

    @Test
    @DisplayName("应解析常见浏览器并归一化本地环回 IP")
    void shouldBuildAndExtractLoginClientMetadata() {
        String ua = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36";
        String json = ConsoleClientDeviceSupport.buildLoginClientMetadataJson("0:0:0:0:0:0:0:1", ua);

        assertThat(json).contains("127.0.0.1").contains("macOS · Chrome");

        ConsoleClientDeviceSupport.LoginClientMetadata parsed =
                ConsoleClientDeviceSupport.extractLoginClientMetadata(json);
        assertThat(parsed.clientIp()).isEqualTo("127.0.0.1");
        assertThat(parsed.deviceLabel()).isEqualTo("macOS · Chrome");
    }

    @Test
    @DisplayName("应区分手机、平板、鸿蒙及移动端 Edge")
    void shouldRecognizeMobileTabletHarmonyAndMobileEdge() {
        assertThat(
                        ConsoleClientDeviceSupport.resolveDeviceName(
                                null,
                                "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Version/18.0 EdgiOS/126.0 Mobile/15E148 Safari/605.1.15"))
                .isEqualTo("iPhone · Edge");
        assertThat(
                        ConsoleClientDeviceSupport.resolveDeviceName(
                                null,
                                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36 EdgA/126.0.0.0"))
                .isEqualTo("Android · Edge");
        assertThat(
                        ConsoleClientDeviceSupport.resolveDeviceName(
                                null,
                                "Mozilla/5.0 (Linux; Android 14; Pixel Tablet) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36"))
                .isEqualTo("Android Tablet · Chrome");
        assertThat(ConsoleClientDeviceSupport.resolveDeviceName(
                        null,
                        "Mozilla/5.0 (Phone; OpenHarmony 5.0) AppleWebKit/537.36 ArkWeb/4.1.6.1 Mobile Safari/537.36"))
                .isEqualTo("HarmonyOS · Safari");
    }

    @Test
    @DisplayName("历史无摘要或非法 JSON 行应回退为空串")
    void shouldFallbackToEmptyWhenLegacyParamsBlankOrInvalid() {
        assertThat(ConsoleClientDeviceSupport.extractLoginClientMetadata(null))
                .isEqualTo(ConsoleClientDeviceSupport.LoginClientMetadata.EMPTY);
        assertThat(ConsoleClientDeviceSupport.extractLoginClientMetadata("not-json"))
                .isEqualTo(ConsoleClientDeviceSupport.LoginClientMetadata.EMPTY);
    }
}

package com.feijimiao.xianyuassistant.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.feijimiao.xianyuassistant.enums.WsSendStatus;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class XianyuWebSocketClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void imageMessageUsesMidOnlyAndFallsBackToDefaultDimensions() throws Exception {
        CapturingClient client = connectedClient("account-1", "seller-user");

        WsSendStatus status = client.sendImageMessageAwaitAck(
                " conversation-1@goofish ", " buyer-1@goofish ",
                " https://img.example.com/a.png ", 0, 0);

        assertThat(status).isEqualTo(WsSendStatus.ACK_OK);
        JsonNode frame = client.lastFrame();
        assertThat(frame.path("headers").path("mid").asText()).isNotBlank();
        assertThat(frame.path("headers").has("sid")).isFalse();
        assertThat(frame.path("headers").size()).isEqualTo(1);

        assertThat(receivers(frame)).containsExactly("buyer-1@goofish", "seller-user@goofish");
        assertThat(frame.path("body").get(0).path("cid").asText()).isEqualTo("conversation-1@goofish");

        JsonNode imageContent = decodeImageContent(frame);
        assertThat(imageContent.path("image").path("pics").get(0).path("width").asInt()).isEqualTo(800);
        assertThat(imageContent.path("image").path("pics").get(0).path("height").asInt()).isEqualTo(600);
        assertThat(imageContent.path("image").path("pics").get(0).path("url").asText())
                .isEqualTo("https://img.example.com/a.png");
    }

    @Test
    void textMessageUsesMidOnlyAndFallsBackToAccountIdForSender() throws Exception {
        CapturingClient client = connectedClient("account-1", null);

        WsSendStatus status = client.sendMessageAwaitAck("cid-1", "buyer-1", "hello");

        assertThat(status).isEqualTo(WsSendStatus.ACK_OK);
        JsonNode frame = client.lastFrame();
        assertThat(frame.path("headers").path("mid").asText()).isNotBlank();
        assertThat(frame.path("headers").has("sid")).isFalse();
        assertThat(frame.path("headers").size()).isEqualTo(1);
        assertThat(receivers(frame)).containsExactly("buyer-1@goofish", "account-1@goofish");
    }

    @Test
    void actualReceiversAreDeduplicatedWhenBuyerEqualsSeller() throws Exception {
        CapturingClient client = connectedClient("account-1", "buyer-1");

        client.sendMessage("cid-1", "buyer-1@goofish", "hello");

        assertThat(receivers(client.lastFrame())).containsExactly("buyer-1@goofish");
    }

    @Test
    void invalidImageArgumentsReturnAckFailWithoutSendingFrame() {
        CapturingClient client = connectedClient("account-1", "seller-user");

        assertThat(client.sendImageMessageAwaitAck(" ", "buyer-1", "https://img.example.com/a.png", 10, 10))
                .isEqualTo(WsSendStatus.ACK_FAIL);
        assertThat(client.sendImageMessageAwaitAck("cid-1", "buyer-1", " ", 10, 10))
                .isEqualTo(WsSendStatus.ACK_FAIL);
        assertThat(client.frames()).isEmpty();
    }

    private CapturingClient connectedClient(String accountId, String myUserId) {
        CapturingClient client = new CapturingClient(accountId);
        ReflectionTestUtils.setField(client, "isConnected", true);
        client.setMyUserId(myUserId);
        return client;
    }

    private List<String> receivers(JsonNode frame) {
        List<String> receivers = new ArrayList<>();
        frame.path("body").get(1).path("actualReceivers")
                .forEach(node -> receivers.add(node.asText()));
        return receivers;
    }

    private JsonNode decodeImageContent(JsonNode frame) throws Exception {
        String encoded = frame.path("body").get(0).path("content").path("custom").path("data").asText();
        String json = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
        return objectMapper.readTree(json);
    }

    private class CapturingClient extends XianyuWebSocketClient {

        private final List<String> sentFrames = new ArrayList<>();

        private CapturingClient(String accountId) {
            super(URI.create("ws://127.0.0.1:1"), Map.of(), accountId, null);
        }

        @Override
        public void send(String text) {
            sentFrames.add(text);
            try {
                JsonNode frame = objectMapper.readTree(text);
                String mid = frame.path("headers").path("mid").asText();
                if (!mid.isBlank()) {
                    completePendingResponse(mid, 200);
                }
            } catch (Exception ignored) {
            }
        }

        private JsonNode lastFrame() throws Exception {
            return objectMapper.readTree(sentFrames.get(sentFrames.size() - 1));
        }

        private List<String> frames() {
            return sentFrames;
        }
    }
}

package com.aquacare.iotdevice.infrastructure;

import com.aquacare.iotdevice.IotProperties;
import com.aquacare.iotdevice.application.DeviceCredentialException;
import com.aquacare.iotdevice.application.MosquittoDynsecGateway;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.eclipse.paho.client.mqttv3.IMqttClient;
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.MqttCallback;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Triển khai {@link MosquittoDynsecGateway} dùng Paho {@link IMqttClient} kết nối lười bằng tài
 * khoản quản trị DynSec tới {@code $CONTROL/dynamic-security/v1} (OOP-52).
 *
 * <p>Tuyệt đối không ghi nhật ký mật khẩu quản trị, mật khẩu thiết bị hay payload lệnh DynSec.
 */
@Component
public class PahoMosquittoDynsecGateway implements MosquittoDynsecGateway, DisposableBean {

  static final String DYNSEC_REQUEST_TOPIC = "$CONTROL/dynamic-security/v1";
  static final String DYNSEC_RESPONSE_TOPIC = "$CONTROL/dynamic-security/v1/response";

  private static final Logger LOG = LoggerFactory.getLogger(PahoMosquittoDynsecGateway.class);
  private static final String ERROR_CODE_BROKER_UNAVAILABLE = "MQTT_BROKER_UNAVAILABLE";
  private static final String ERROR_MESSAGE_BROKER_UNAVAILABLE =
      "Không thể kết nối hoặc đồng bộ tài khoản với MQTT broker. Vui lòng thử lại sau.";
  private static final int DEFAULT_PRIORITY = -1;
  private static final int MIN_CONNECT_TIMEOUT_SECONDS = 2;
  private static final int MAX_CONNECT_TIMEOUT_SECONDS = 10;

  private final IotProperties properties;
  private final ObjectMapper objectMapper;
  private final ClientFactory clientFactory;
  private final Object connectionLock = new Object();
  private final ConcurrentHashMap<String, PendingRequest> pendingResponses =
      new ConcurrentHashMap<>();

  private volatile IMqttClient client;

  @Autowired
  public PahoMosquittoDynsecGateway(IotProperties properties, ObjectMapper objectMapper) {
    this(properties, objectMapper, (uri, cid) -> new MqttClient(uri, cid, new MemoryPersistence()));
  }

  PahoMosquittoDynsecGateway(
      IotProperties properties, ObjectMapper objectMapper, ClientFactory clientFactory) {
    this.properties = Objects.requireNonNull(properties, "properties must not be null");
    this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    this.clientFactory = Objects.requireNonNull(clientFactory, "clientFactory must not be null");
  }

  @Override
  public void createOrRecoverDevice(String compactMac, String roleName, char[] rawPassword) {
    ensureRoleExact(roleName, compactMac);

    DynsecResponse createResponse = sendCreateClient(compactMac, roleName, rawPassword);
    if (createResponse.isSuccess()) {
      return;
    }
    if (!createResponse.errorContains("client already exists")) {
      LOG.warn(
          "MQTT DynSec createClient failed for MAC={}: {}", compactMac, createResponse.error());
      throw brokerUnavailableException(null);
    }

    LOG.warn(
        "MQTT DynSec client already exists for MAC={}; recovering credentials and role",
        compactMac);
    requireSuccess("disableClient", compactMac, sendDisableClient(compactMac));
    requireSuccess(
        "setClientPassword", compactMac, sendSetClientPassword(compactMac, rawPassword));
    DynsecResponse addRoleResponse = sendAddClientRole(compactMac, roleName);
    if (!addRoleResponse.isSuccess() && !addRoleResponse.errorContains("already")) {
      LOG.warn(
          "MQTT DynSec addClientRole failed during recovery for MAC={}: {}",
          compactMac,
          addRoleResponse.error());
      throw brokerUnavailableException(null);
    }
    requireSuccess("enableClient", compactMac, sendEnableClient(compactMac));
  }

  @Override
  public void rotateDevicePassword(String compactMac, String roleName, char[] rawPassword) {
    ensureRoleExists(roleName, compactMac);

    DynsecResponse disableResponse = sendDisableClient(compactMac);
    if (!disableResponse.isSuccess()) {
      if (disableResponse.errorContains("client not found")) {
        LOG.warn(
            "MQTT DynSec client not found during rotation for MAC={}; recreating client",
            compactMac);
        requireSuccess(
            "createClient", compactMac, sendCreateClient(compactMac, roleName, rawPassword));
        return;
      }
      LOG.warn(
          "MQTT DynSec disableClient failed during rotation for MAC={}: {}",
          compactMac,
          disableResponse.error());
      throw brokerUnavailableException(null);
    }

    requireSuccess(
        "setClientPassword", compactMac, sendSetClientPassword(compactMac, rawPassword));
    DynsecResponse addRoleResponse = sendAddClientRole(compactMac, roleName);
    if (!addRoleResponse.isSuccess() && !addRoleResponse.errorContains("already")) {
      LOG.warn(
          "MQTT DynSec addClientRole failed during rotation for MAC={}: {}",
          compactMac,
          addRoleResponse.error());
      throw brokerUnavailableException(null);
    }
    requireSuccess("enableClient", compactMac, sendEnableClient(compactMac));
  }

  @Override
  public void disableDevice(String compactMac) {
    DynsecResponse response = sendDisableClient(compactMac);
    if (response.isSuccess()) {
      return;
    }
    if (response.errorContains("client not found")) {
      LOG.warn("MQTT DynSec client already absent on broker when disabling MAC={}", compactMac);
      return;
    }
    LOG.warn("MQTT DynSec disableClient failed for MAC={}: {}", compactMac, response.error());
    throw brokerUnavailableException(null);
  }

  @Override
  public void destroy() {
    resetClient(null);
  }

  private void ensureRoleExact(String roleName, String compactMac) {
    DynsecResponse createRoleResponse = sendCreateRole(roleName, compactMac);
    if (createRoleResponse.isSuccess()) {
      return;
    }
    if (!createRoleResponse.errorContains("role already exists")) {
      LOG.warn(
          "MQTT DynSec createRole failed for role={}: {}", roleName, createRoleResponse.error());
      throw brokerUnavailableException(null);
    }

    DynsecResponse deleteRoleResponse = sendDeleteRole(roleName);
    if (!deleteRoleResponse.isSuccess() && !deleteRoleResponse.errorContains("role not found")) {
      LOG.warn(
          "MQTT DynSec deleteRole failed for role={}: {}", roleName, deleteRoleResponse.error());
      throw brokerUnavailableException(null);
    }
    requireSuccess("createRole", compactMac, sendCreateRole(roleName, compactMac));
  }

  private void ensureRoleExists(String roleName, String compactMac) {
    DynsecResponse createRoleResponse = sendCreateRole(roleName, compactMac);
    if (createRoleResponse.isSuccess() || createRoleResponse.errorContains("role already exists")) {
      return;
    }
    LOG.warn(
        "MQTT DynSec createRole failed for role={}: {}", roleName, createRoleResponse.error());
    throw brokerUnavailableException(null);
  }

  private DynsecResponse sendCreateRole(String roleName, String compactMac) {
    Map<String, Object> command = new LinkedHashMap<>();
    command.put("command", "createRole");
    command.put("rolename", roleName);
    command.put("acls", buildDeviceAcls(compactMac));
    return sendCommand("createRole", command);
  }

  private DynsecResponse sendDeleteRole(String roleName) {
    Map<String, Object> command = new LinkedHashMap<>();
    command.put("command", "deleteRole");
    command.put("rolename", roleName);
    return sendCommand("deleteRole", command);
  }

  private DynsecResponse sendCreateClient(String compactMac, String roleName, char[] rawPassword) {
    Map<String, Object> roleRef = new LinkedHashMap<>();
    roleRef.put("rolename", roleName);
    roleRef.put("priority", DEFAULT_PRIORITY);

    Map<String, Object> command = new LinkedHashMap<>();
    command.put("command", "createClient");
    command.put("username", compactMac);
    command.put("password", new String(rawPassword));
    command.put("roles", List.of(roleRef));
    return sendCommand("createClient", command);
  }

  private DynsecResponse sendDisableClient(String compactMac) {
    Map<String, Object> command = new LinkedHashMap<>();
    command.put("command", "disableClient");
    command.put("username", compactMac);
    return sendCommand("disableClient", command);
  }

  private DynsecResponse sendEnableClient(String compactMac) {
    Map<String, Object> command = new LinkedHashMap<>();
    command.put("command", "enableClient");
    command.put("username", compactMac);
    return sendCommand("enableClient", command);
  }

  private DynsecResponse sendSetClientPassword(String compactMac, char[] rawPassword) {
    Map<String, Object> command = new LinkedHashMap<>();
    command.put("command", "setClientPassword");
    command.put("username", compactMac);
    command.put("password", new String(rawPassword));
    return sendCommand("setClientPassword", command);
  }

  private DynsecResponse sendAddClientRole(String compactMac, String roleName) {
    Map<String, Object> command = new LinkedHashMap<>();
    command.put("command", "addClientRole");
    command.put("username", compactMac);
    command.put("rolename", roleName);
    command.put("priority", DEFAULT_PRIORITY);
    return sendCommand("addClientRole", command);
  }

  private static List<Map<String, Object>> buildDeviceAcls(String compactMac) {
    String prefix = "aquacare/nodes/" + compactMac + "/";
    return List.of(
        aclEntry("publishClientSend", prefix + "telemetry"),
        aclEntry("publishClientSend", prefix + "heartbeat"),
        aclEntry("publishClientSend", prefix + "offline-sync"),
        aclEntry("publishClientSend", prefix + "ack"),
        aclEntry("subscribeLiteral", prefix + "commands"),
        aclEntry("publishClientReceive", prefix + "commands"),
        aclEntry("unsubscribeLiteral", prefix + "commands"));
  }

  private static Map<String, Object> aclEntry(String aclType, String topic) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("acltype", aclType);
    entry.put("topic", topic);
    entry.put("priority", DEFAULT_PRIORITY);
    entry.put("allow", true);
    return entry;
  }

  private DynsecResponse sendCommand(String commandName, Map<String, Object> command) {
    String correlationId = UUID.randomUUID().toString();
    command.put("correlationData", correlationId);
    byte[] payloadBytes = serializeEnvelope(command);
    CompletableFuture<DynsecResponse> future = new CompletableFuture<>();

    IMqttClient mqttClient = null;
    try {
      mqttClient = ensureConnected();
      pendingResponses.put(correlationId, new PendingRequest(mqttClient, future));
      MqttMessage message = new MqttMessage(payloadBytes);
      message.setQos(1);
      message.setRetained(false);
      mqttClient.publish(DYNSEC_REQUEST_TOPIC, message);
      return future.get(properties.mqtt().dynsecTimeoutMs(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      resetClient(mqttClient);
      throw brokerUnavailableException(ex);
    } catch (TimeoutException ex) {
      LOG.warn(
          "MQTT DynSec command '{}' timed out after {} ms",
          commandName,
          properties.mqtt().dynsecTimeoutMs());
      resetClient(mqttClient);
      throw brokerUnavailableException(ex);
    } catch (ExecutionException ex) {
      resetClient(mqttClient);
      if (ex.getCause() instanceof DeviceCredentialException credentialException) {
        throw credentialException;
      }
      throw brokerUnavailableException(ex.getCause());
    } catch (MqttException ex) {
      LOG.warn(
          "MQTT DynSec transport error during command '{}': reasonCode={}",
          commandName,
          ex.getReasonCode());
      resetClient(mqttClient);
      throw brokerUnavailableException(ex);
    } finally {
      pendingResponses.remove(correlationId);
      Arrays.fill(payloadBytes, (byte) 0);
    }
  }

  private IMqttClient ensureConnected() {
    IMqttClient existing = client;
    if (existing != null && existing.isConnected()) {
      return existing;
    }
    synchronized (connectionLock) {
      if (client != null && client.isConnected()) {
        return client;
      }
      IotProperties.Mqtt mqtt = properties.mqtt();
      if (mqtt.adminPassword() == null || mqtt.adminPassword().isBlank()) {
        LOG.error("MQTT_ADMIN_PASSWORD is blank; cannot execute Mosquitto DynSec command");
        throw brokerUnavailableException(null);
      }

      closeQuietly(client);
      client = null;

      IMqttClient newClient = null;
      char[] adminPwdChars = mqtt.adminPassword().toCharArray();
      try {
        newClient = clientFactory.create(mqtt.url(), mqtt.clientId() + "-dynsec");
        newClient.setCallback(new DynsecCallback(newClient));

        MqttConnectOptions options = new MqttConnectOptions();
        options.setUserName(mqtt.adminUsername());
        options.setPassword(adminPwdChars);
        options.setCleanSession(true);
        options.setAutomaticReconnect(false);
        int timeoutSeconds =
            (int)
                Math.max(
                    MIN_CONNECT_TIMEOUT_SECONDS,
                    Math.min(
                        MAX_CONNECT_TIMEOUT_SECONDS,
                        Math.ceilDiv(mqtt.dynsecTimeoutMs(), 1_000L)));
        options.setConnectionTimeout(timeoutSeconds);

        newClient.connect(options);
        newClient.subscribe(DYNSEC_RESPONSE_TOPIC, 1);
        client = newClient;
        return newClient;
      } catch (MqttException ex) {
        LOG.warn(
            "Failed to connect or subscribe MQTT DynSec admin client: reasonCode={}",
            ex.getReasonCode());
        closeQuietly(newClient);
        throw brokerUnavailableException(ex);
      } finally {
        Arrays.fill(adminPwdChars, '\0');
      }
    }
  }

  private void resetClient(IMqttClient failedClient) {
    synchronized (connectionLock) {
      if (failedClient != null && client != failedClient) {
        closeQuietly(failedClient);
        failPendingFor(failedClient, null);
        return;
      }
      IMqttClient toClose = client;
      client = null;
      closeQuietly(toClose);
      failPendingFor(failedClient != null ? failedClient : toClose, null);
    }
  }

  private void failPendingFor(IMqttClient targetClient, Throwable cause) {
    DeviceCredentialException failure = brokerUnavailableException(cause);
    for (Map.Entry<String, PendingRequest> entry : pendingResponses.entrySet()) {
      PendingRequest pending = entry.getValue();
      if (targetClient == null || pending.owner() == targetClient) {
        if (pendingResponses.remove(entry.getKey(), pending)) {
          pending.future().completeExceptionally(failure);
        }
      }
    }
  }

  private void handleResponsePayload(IMqttClient sourceClient, byte[] payload) {
    if (payload == null || payload.length == 0) {
      return;
    }
    JsonNode root;
    try {
      root = objectMapper.readTree(payload);
    } catch (IOException ex) {
      LOG.warn("Ignoring malformed MQTT DynSec response JSON");
      return;
    }
    JsonNode responses = root.get("responses");
    if (responses == null || !responses.isArray()) {
      return;
    }
    for (JsonNode item : responses) {
      JsonNode correlationNode = item.get("correlationData");
      if (correlationNode == null || !correlationNode.isTextual()) {
        continue;
      }
      String correlationData = correlationNode.asText();
      String command = item.path("command").asText("");
      JsonNode errorNode = item.get("error");
      String error = errorNode != null && errorNode.isTextual() ? errorNode.asText() : null;
      PendingRequest pending = pendingResponses.get(correlationData);
      if (pending != null
          && pending.owner() == sourceClient
          && pendingResponses.remove(correlationData, pending)) {
        pending.future().complete(new DynsecResponse(command, error));
      }
    }
  }

  private byte[] serializeEnvelope(Map<String, Object> command) {
    try {
      return objectMapper.writeValueAsBytes(Map.of("commands", List.of(command)));
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Không thể tuần tự hóa lệnh Mosquitto DynSec", ex);
    }
  }

  private static void requireSuccess(
      String commandName, String compactMac, DynsecResponse response) {
    if (!response.isSuccess()) {
      LOG.warn(
          "MQTT DynSec {} failed for MAC={}: {}", commandName, compactMac, response.error());
      throw brokerUnavailableException(null);
    }
  }

  private static void closeQuietly(IMqttClient mqttClient) {
    if (mqttClient == null) {
      return;
    }
    try {
      if (mqttClient.isConnected()) {
        mqttClient.disconnectForcibly(500L, 500L);
      }
    } catch (MqttException ex) {
      LOG.debug("Ignoring disconnect error while closing DynSec client");
    }
    try {
      mqttClient.close();
    } catch (MqttException ex) {
      LOG.debug("Ignoring close error while closing DynSec client");
    }
  }

  private static DeviceCredentialException brokerUnavailableException(Throwable cause) {
    return cause == null
        ? new DeviceCredentialException(
            HttpStatus.SERVICE_UNAVAILABLE,
            ERROR_CODE_BROKER_UNAVAILABLE,
            ERROR_MESSAGE_BROKER_UNAVAILABLE)
        : new DeviceCredentialException(
            HttpStatus.SERVICE_UNAVAILABLE,
            ERROR_CODE_BROKER_UNAVAILABLE,
            ERROR_MESSAGE_BROKER_UNAVAILABLE,
            cause);
  }

  @FunctionalInterface
  interface ClientFactory {
    IMqttClient create(String serverUri, String clientId) throws MqttException;
  }

  private record PendingRequest(IMqttClient owner, CompletableFuture<DynsecResponse> future) {}

  private record DynsecResponse(String command, String error) {
    boolean isSuccess() {
      return error == null || error.isBlank();
    }

    boolean errorContains(String needle) {
      return error != null
          && error.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT));
    }
  }

  private final class DynsecCallback implements MqttCallback {

    private final IMqttClient owner;

    private DynsecCallback(IMqttClient owner) {
      this.owner = owner;
    }

    @Override
    public void connectionLost(Throwable cause) {
      synchronized (connectionLock) {
        if (client != owner) {
          LOG.debug("Ignoring stale connectionLost callback from replaced DynSec client");
          failPendingFor(owner, cause);
          return;
        }
        client = null;
      }
      LOG.warn(
          "MQTT DynSec admin connection lost: {}",
          cause == null ? "unknown" : cause.getClass().getSimpleName());
      failPendingFor(owner, cause);
    }

    @Override
    public void messageArrived(String topic, MqttMessage message) {
      if (DYNSEC_RESPONSE_TOPIC.equals(topic) && message != null) {
        handleResponsePayload(owner, message.getPayload());
      }
    }

    @Override
    public void deliveryComplete(IMqttDeliveryToken token) {
      // Không cần xử lý thêm khi gói lệnh QoS 1 đã gửi xong.
    }
  }
}

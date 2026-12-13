/*
 * Copyright Debezium Authors.
 *
 * Licensed under the Apache Software License version 2.0, available at http://www.apache.org/licenses/LICENSE-2.0
 */
package io.debezium.examples.graphql.wsclient;

import java.net.URI;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.extensions.IExtension;
import org.java_websocket.protocols.IProtocol;
import org.java_websocket.protocols.Protocol;
import org.java_websocket.handshake.ServerHandshake;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public class SimpleWebSocketClient extends WebSocketClient {

	private final static Logger LOG = LoggerFactory.getLogger(SimpleWebSocketClient.class);

	/** The sub-protocol of the GraphQL over WebSocket protocol, see https://github.com/enisdenjo/graphql-ws/blob/master/PROTOCOL.md */
	private static final String SUBPROTOCOL = "graphql-transport-ws";
	private static final String SUBSCRIPTION_ID = "1";

	private final ObjectMapper mapper = new ObjectMapper();
	private final String subscriptionQuery;
	private final Consumer<String> responseHandler;

	public SimpleWebSocketClient(URI serverUri, String subscriptionQuery, Consumer<String> responseHandler) {
		super(serverUri, new Draft_6455(Collections.<IExtension>emptyList(), Collections.<IProtocol>singletonList(new Protocol(SUBPROTOCOL))));

		this.subscriptionQuery = subscriptionQuery;
		this.responseHandler = responseHandler;
	}

	@Override
	public void onOpen(ServerHandshake handshakedata) {
		LOG.debug("Initializing connection to Server");

		sendMessage("connection_init", null, null);
	}

	@Override
	public void onMessage(String message) {
		LOG.debug("onMessage " + message);

		try {
			JsonNode node = mapper.readTree(message);
			String type = node.path("type").asText();

			switch (type) {
				case "connection_ack":
					LOG.debug("Sending Subscription Query to Server");
					Map<String, Object> payload = new LinkedHashMap<>();
					payload.put("query", subscriptionQuery);
					sendMessage("subscribe", SUBSCRIPTION_ID, payload);
					break;
				case "next":
					// the payload is a GraphQL response with the "data" and "errors" fields
					responseHandler.accept(node.get("payload").toString());
					break;
				case "error":
					// the payload is the list of errors
					responseHandler.accept("{\"errors\":" + node.get("payload") + "}");
					break;
				case "ping":
					sendMessage("pong", null, null);
					break;
				case "complete":
					LOG.info("Subscription completed by the server");
					close();
					break;
				default:
					LOG.debug("Ignoring message of type {}", type);
			}
		}
		catch (Exception e) {
			throw new RuntimeException("Could not process message from server: " + e, e);
		}
	}

	private void sendMessage(String type, String id, Object payload) {
		Map<String, Object> message = new LinkedHashMap<>();
		message.put("type", type);
		if (id != null) {
			message.put("id", id);
		}
		if (payload != null) {
			message.put("payload", payload);
		}
		try {
			send(mapper.writeValueAsString(message));
		}
		catch (Exception e) {
			throw new RuntimeException("Could not send message to server: " + e, e);
		}
	}

	@Override
	public void onClose(int code, String reason, boolean remote) {
		LOG.info("Connection closed with code {}: {} ({})", code, reason, remote);
	}

	@Override
	public void onError(Exception ex) {
		LOG.error("An error occurred: " + ex, ex);

	}

}

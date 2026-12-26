package Zeze.Component;

import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import Zeze.AppBase;
import Zeze.Application;
import Zeze.Net.Binary;
import Zeze.Netty.HttpExchange;
import Zeze.Netty.HttpServer;
import Zeze.Serialize.Encodable;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Table;
import Zeze.Transaction.TableWalkKey;
import Zeze.Transaction.TableX;
import Zeze.Util.Json;
import Zeze.Util.JsonWriter;
import Zeze.Util.OutLong;
import Zeze.Util.Str;
import Zeze.Util.TaskSpec;
import io.netty.handler.codec.http.DefaultHttpHeaders;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpResponseStatus;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * 数据库管理 Web 端点：全库读/写/删/清表（token 鉴权）。
 * Binary 键的列表、分页、读写和删除可统一传 binaryKey=hex，键格式为 hex: 后接完整十六进制。
 * 未传此参数时继续按 UTF-8 解析输入，列表沿用原有显示格式。
 */
public class DbWeb extends AbstractDbWeb {
	private static final Logger logger = LogManager.getLogger(DbWeb.class);

	// Index 页保持开放，数据端点强制 token 鉴权；未显式传入时自动生成随机 token 并记录日志
	private static final String TOKEN_HEADER = "X-Zeze-Token";
	private static final String TOKEN_QUERY_KEY = "token";
	private final String token;

	private Application requireZeze() {
		var app = zeze;
		if (app == null)
			throw new IllegalStateException("DbWeb has not been initialized");
		return app;
	}

	public DbWeb() {
		this(null);
	}

	/**
	 * 构造DbWeb。
	 *
	 * @param token 鉴权token；null/空白时自动生成随机token并打日志（默认强制鉴权、零配置可用）
	 */
	public DbWeb(@Nullable String token) {
		this.token = token != null && !token.isBlank() ? token : generateToken();
		logger.warn("DbWeb enabled: db web endpoints require token"
						+ " (pass via '{}' header or '{}' query param). token={}",
				TOKEN_HEADER, TOKEN_QUERY_KEY, this.token);
	}

	static String generateToken() {
		var bytes = new byte[24];
		new SecureRandom().nextBytes(bytes);
		return Base64.getEncoder().encodeToString(bytes);
	}

	/** token校验：X-Zeze-Token头或token查询参数携带，MessageDigest常量时间比较。 */
	static boolean checkToken(String token, HttpExchange x) {
		var request = x.request();
		var presented = request != null ? request.headers().get(TOKEN_HEADER) : null;
		if (presented == null)
			presented = x.queryMap().get(TOKEN_QUERY_KEY);
		return presented != null && MessageDigest.isEqual(
				token.getBytes(StandardCharsets.UTF_8), presented.getBytes(StandardCharsets.UTF_8));
	}

	/** token失配403并代回应答；返回false时servlet不得继续处理。 */
	private boolean checkAuth(HttpExchange x) {
		if (checkToken(token, x))
			return true;
		logger.warn("DbWeb: reject unauthorized request from {}", x.channel().remoteAddress());
		x.close(x.sendPlainText(HttpResponseStatus.FORBIDDEN, "forbidden"));
		return false;
	}

	private @Nullable Application zeze;
	private @Nullable String indexHtml;

	public static String toJsonForView(@Nullable Object obj) {
		var jw = JsonWriter.local();
		try {
			return jw.clear().setFlagsAndDepthLimit(JsonWriter.FLAG_PRETTY_FORMAT_AND_WRAP_ELEMENT, 16)
					.write(obj).toString();
		} finally {
			jw.clear();
		}
	}

	public static String toJsonForCompact(@Nullable Object obj) {
		var jw = JsonWriter.local();
		try {
			return jw.clear().setFlagsAndDepthLimit(JsonWriter.FLAG_NO_QUOTE_KEY, 16).write(obj).toString();
		} finally {
			jw.clear();
		}
	}

	@Override
	public void Initialize(AppBase app) throws Exception {
		logger.debug("start db web");
		super.Initialize(app);
		zeze = app.getZeze();

		try (InputStream inputStream = getClass().getClassLoader().getResourceAsStream("DbWebIndex.html")) {
			if (inputStream != null) {
				try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
					indexHtml = reader.lines().collect(Collectors.joining("\n"));
				}
			} else {
				logger.info("DbWebIndex.html not found");
			}
		}
	}

	public void SetIndexHtml(String indexHtml) {
		Objects.requireNonNull(indexHtml);
		this.indexHtml = indexHtml;
	}

	@Override
	protected void OnServletIndex(HttpExchange x) {
		var html = indexHtml;
		if (html == null)
			throw new IllegalStateException("DbWebIndex.html is not loaded");
		x.sendHtml(HttpResponseStatus.OK, html);
	}

	@Override
	protected void OnServletListTable(HttpExchange x) {
		if (!checkAuth(x))
			return;
		try {
			var tables = requireZeze().getTables().values().stream().map(Table::getName).toArray();
			x.sendJson(HttpResponseStatus.OK, toJsonForView(tables));
		} catch (Exception e) {
			x.sendPlainText(HttpResponseStatus.OK, Str.stacktrace(e));
		}
	}

	private static Object parseKey(TableX<?, ?> table, String key, @Nullable String binaryKey) {
		var keyType = table.getKeyClass();
		if (keyType == Long.class)
			return Long.parseLong(key);
		if (keyType == Integer.class)
			return Integer.parseInt(key);
		if (keyType == String.class)
			return key;
		if (keyType == Binary.class) {
			if (binaryKey == null)
				return new Binary(key);
			if (!binaryKey.equals("hex") || !key.startsWith("hex:"))
				throw new IllegalArgumentException("expected binaryKey=hex and hex: key");
			return new Binary(HexFormat.of().parseHex(key, 4, key.length()));
		}
		if (Encodable.class.isAssignableFrom(keyType)) { // BeanKey
			var parsed = Json.parse(key, keyType);
			if (parsed == null)
				throw new IllegalArgumentException("parse key failed for table " + table.getName() + ": " + key);
			return parsed;
		}
		throw new IllegalStateException("ERROR: unsupported key of " + keyType + " for table " + table.getName());
	}

	@SuppressWarnings("unchecked")
	public static <K extends Comparable<K>, V extends Bean> @Nullable K walkKey(TableX<?, ?> table, @Nullable Object exclusiveStartKey,
																	  int proposeLimit, TableWalkKey<?> callback) throws Exception {
		return ((TableX<K, V>)table).walkKey((K)exclusiveStartKey, proposeLimit, (TableWalkKey<K>)callback);
	}

	static class WalkTableResult {
		public @Nullable List<String> keys;
		public boolean hasMore;
	}

	@Override
	protected void OnServletWalkTable(HttpExchange x) {
		if (!checkAuth(x))
			return;
		try {
			var qm = x.queryMap();
			var tableName = qm.get("t");
			var key = qm.get("k");
			var n = qm.get("n");
			Objects.requireNonNull(tableName, "tableName");
			// 下界钳制为 1，防止分页死循环
			var count = n != null ? Math.max(1, Math.min(Integer.parseInt(n), 1_000_000)) : 100;
			var table = (TableX<?, ?>)requireZeze().getTable(tableName);
			if (table == null) {
				x.sendPlainText(HttpResponseStatus.OK, "not found table: \"" + tableName + '"');
				return;
			}
			List<String> keys = new ArrayList<>();
			// 多取一条试探，以第 count+1 条是否存在准确判断 hasMore
			var binaryKey = qm.get("binaryKey");
			walkKey(table, key != null && !key.isEmpty() ? parseKey(table, key, binaryKey) : null, count + 1, k -> {
				if (k instanceof Binary b && "hex".equals(binaryKey))
					keys.add("hex:" + HexFormat.of().formatHex(b.copyIf()));
				else
					keys.add(k instanceof Encodable ? toJsonForCompact(k) : k.toString());
				return keys.size() <= count;
			});

			boolean hasMore = keys.size() > count;
			if (hasMore)
				keys.remove(keys.size() - 1); // 丢弃试探条

			WalkTableResult res = new WalkTableResult();
			res.keys = keys;
			res.hasMore = hasMore;

			x.sendJson(HttpResponseStatus.OK, toJsonForView(res));
		} catch (Exception e) {
			x.sendPlainText(HttpResponseStatus.INTERNAL_SERVER_ERROR, Str.stacktrace(e));
		}
	}

	@SuppressWarnings("unchecked")
	private static <K extends Comparable<K>> @Nullable Bean selectDirty(TableX<?, ?> table, Object key) {
		return ((TableX<K, ?>)table).selectDirty((K)key);
	}

	@Override
	protected void OnServletGetValue(HttpExchange x) {
		if (!checkAuth(x))
			return;
		try {
			var qm = x.queryMap();
			var tableName = qm.get("t");
			var key = qm.get("k");
			Objects.requireNonNull(tableName, "tableName");
			Objects.requireNonNull(key, "key");
			var table = (TableX<?, ?>)requireZeze().getTable(tableName);
			if (table == null) {
				x.sendPlainText(HttpResponseStatus.OK, "not found table: \"" + tableName + '"');
				return;
			}
			var k = parseKey(table, key, qm.get("binaryKey"));
			var v = selectDirty(table, k);
			x.sendJson(HttpResponseStatus.OK, toJsonForView(v));
		} catch (Exception e) {
			x.sendPlainText(HttpResponseStatus.INTERNAL_SERVER_ERROR, Str.stacktrace(e));
		}
	}

	@SuppressWarnings("unchecked")
	private static <K extends Comparable<K>, V extends Bean> void put(TableX<?, ?> table, Object key, Object value) {
		((TableX<K, V>)table).put((K)key, (V)value);
	}

	@Override
	protected void OnServletPutRecord(HttpExchange x) {
		if (!checkAuth(x))
			return;
		try {
			var qm = x.queryMap();
			var tableName = qm.get("t");
			var key = qm.get("k");
			String value = x.contentString();
			Objects.requireNonNull(tableName, "tableName");
			Objects.requireNonNull(key, "key");
			var table = (TableX<?, ?>)requireZeze().getTable(tableName);
			if (table == null) {
				x.sendPlainText(HttpResponseStatus.OK, "not found table: \"" + tableName + '"');
				return;
			}
			var k = parseKey(table, key, qm.get("binaryKey"));
			var valueClass = table.getValueClass();
			var v = Json.parse(value, valueClass);
			if (v == null) {
				x.sendPlainText(HttpResponseStatus.BAD_REQUEST, "parse value failed!");
				return;
			}
			put(table, k, v);
			x.sendPlainText(HttpResponseStatus.OK, "PutRecord done!");
		} catch (Exception e) {
			x.sendPlainText(HttpResponseStatus.INTERNAL_SERVER_ERROR, Str.stacktrace(e));
		}
	}

	@SuppressWarnings("unchecked")
	private static <K extends Comparable<K>> void remove(TableX<?, ?> table, Object key) {
		((TableX<K, ?>)table).remove((K)key);
	}

	@Override
	protected void OnServletDeleteRecord(HttpExchange x) {
		if (!checkAuth(x))
			return;
		try {
			var qm = x.queryMap();
			var tableName = qm.get("t");
			var key = qm.get("k");
			Objects.requireNonNull(tableName, "tableName");
			Objects.requireNonNull(key, "key");
			var table = (TableX<?, ?>)requireZeze().getTable(tableName);
			if (table == null) {
				x.sendPlainText(HttpResponseStatus.BAD_REQUEST, "not found table: \"" + tableName + '"');
				return;
			}
			var k = parseKey(table, key, qm.get("binaryKey"));
			remove(table, k);
			x.sendPlainText(HttpResponseStatus.OK, "DeleteRecord done!");
		} catch (Exception e) {
			x.sendPlainText(HttpResponseStatus.INTERNAL_SERVER_ERROR, Str.stacktrace(e));
		}
	}

	public <K extends Comparable<K>, V extends Bean> void clearTable(TableX<K, V> table, @Nullable Predicate<@Nullable K> batchCallback) throws Exception {
		final var DELETE_BATCH_COUNT = 100;
		K lastKey = null;
		do {
			var keys = new ArrayList<K>();
			lastKey = table.walkKey(lastKey, DELETE_BATCH_COUNT, k -> {
				keys.add(k);
				return keys.size() < DELETE_BATCH_COUNT;
			});
			var rc = TaskSpec.ofProcedure(requireZeze().newProcedure(() -> {
				for (var key : keys)
					table.remove(key);
				return Procedure.Success;
			}, "DbWeb.clearTable")).call();
			// lastKey 游标已推进，批删除失败必须中止报错避免静默残留（幂等可重跑）
			if (rc != Procedure.Success)
				throw new RuntimeException("clearTable batch fail. table=" + table.getName()
						+ ", batchSize=" + keys.size() + ", rc=" + rc);
			if (batchCallback != null && !batchCallback.test(lastKey))
				break;
		} while (lastKey != null);
	}

	@Override
	protected void OnServletClearTable(HttpExchange x) {
		var beginStream = false;
		try {
			if (!checkAuth(x)) // 守卫必须在beginStream之前：流式应答开始后无法再回403
				return;
			var qm = x.queryMap();
			var tableName = qm.get("t");
			Objects.requireNonNull(tableName, "tableName");
			var table = (TableX<?, ?>)requireZeze().getTable(tableName);
			x.beginStream(HttpResponseStatus.OK, HttpServer.setDate(new DefaultHttpHeaders())
					.set(HttpHeaderNames.CONNECTION, HttpHeaderValues.KEEP_ALIVE));
			beginStream = true;
			x.sendStream(("ClearTable '" + tableName + "' begin ...\n").getBytes(StandardCharsets.UTF_8));
			if (table != null) {
				var t = new OutLong(System.nanoTime());
				clearTable(table, lastKey -> {
					var t1 = System.nanoTime();
					if (t1 - t.value >= 1_000_000_000L && lastKey != null) {
						t.value = t1;
						x.sendStream(("  key: " + lastKey).getBytes(StandardCharsets.UTF_8));
					}
					return true;
				});
				x.sendStream("ClearTable done!".getBytes(StandardCharsets.UTF_8));
			} else
				x.sendStream("not found table!".getBytes(StandardCharsets.UTF_8));
			x.endStream();
		} catch (Exception e) {
			if (beginStream) {
				x.sendStream(Str.stacktrace(e).getBytes(StandardCharsets.UTF_8));
				x.endStream();
			} else
				x.sendPlainText(HttpResponseStatus.OK, Str.stacktrace(e));
		}
	}
}

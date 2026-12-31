package Zeze.Services;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.concurrent.Callable;
import Zeze.AppBase;
import Zeze.Netty.HttpExchange;
import Zeze.Netty.HttpFileUploadHandle;
import Zeze.Netty.HttpServer;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.multipart.Attribute;
import io.netty.handler.codec.http.multipart.InterfaceHttpPostRequestDecoder;
import org.jspecify.annotations.Nullable;

/**
 * HTTP 动态类执行端点：接收上传的 class 字节码并加载执行（Runnable/Callable/main）。
 * 【安全警示】本端点等价于任意代码执行，必须仅绑定回环/内网并强制 token 鉴权（经 X-Zeze-Token 头或 token 参数传递）。
 */
public class RunClassServer implements HttpFileUploadHandle {
	private static final org.apache.logging.log4j.Logger logger =
			org.apache.logging.log4j.LogManager.getLogger(RunClassServer.class);
	private final String uploadDir;
	private final String fileVarName;
	private final String token;

	/**
	 * 构造RunClassServer（token自动生成，见类注释）。
	 *
	 * @param app         应用App实例
	 * @param urlPath     上传文件的urlPath
	 * @param uploadDir   上传文件的目录
	 * @param fileVarName 上传文件名查询Key，
	 *                    比如直接上传的url:/upload?fileVarName=xxx
	 *                    或者表单中&lt;input type="file" name="fileVarName" multiple&gt;
	 */
	public RunClassServer(AppBase app,
						  String urlPath,
						  String uploadDir,
						  String fileVarName) {
		this(app.requireHttpServer(), urlPath, uploadDir, fileVarName, null);
	}

	/**
	 * 构造RunClassServer。
	 *
	 * @param token 鉴权token；null/空白时自动生成随机token并打日志（默认强制鉴权、
	 *              零配置可用）
	 */
	public RunClassServer(AppBase app,
						  String urlPath,
						  String uploadDir,
					  String fileVarName,
					  @Nullable String token) {
		this(app.requireHttpServer(), urlPath, uploadDir, fileVarName, token);
	}

	public RunClassServer(HttpServer httpServer,
						  String urlPath,
						  String uploadDir,
						  String fileVarName) {
		this(httpServer, urlPath, uploadDir, fileVarName, null);
	}

	public RunClassServer(HttpServer httpServer,
						  String urlPath,
						  String uploadDir,
						  String fileVarName,
						  @Nullable String token) {
		this.uploadDir = uploadDir;
		this.fileVarName = fileVarName;
		this.token = token != null && !token.isBlank() ? token : ReloadClassServer.generateToken();
		logger.warn("RunClassServer '{}' enabled: run-class endpoint requires token"
						+ " (pass via '{}' header or '{}' query param). token={}",
				urlPath, ReloadClassServer.TOKEN_HEADER, ReloadClassServer.TOKEN_QUERY_KEY, this.token);
		httpServer.addHandler(urlPath, DispatchMode.Normal, this);
	}

	@Override
	public String getFileNameQueryKey() {
		return fileVarName;
	}

	@Override
	public void onEndRequest(HttpExchange x,
							 InterfaceHttpPostRequestDecoder decoder) throws Exception {
		var fileUpload = ReloadClassServer.checkTokenAndTakeUpload(logger, "RunClassServer", "run",
				token, x, decoder, getFileNameQueryKey());
		if (fileUpload == null)
			return;
		var patchFileName = fileUpload.getFilename();
		//noinspection ResultOfMethodCallIgnored
		new File(uploadDir).mkdirs();
		final File destFile; // 落盘路径必须经净化：客户端可控文件名不得携带目录成分
		try {
			destFile = HttpFileUploadHandle.sanitizeDestFile(new File(uploadDir), patchFileName);
		} catch (IllegalArgumentException e) {
			logger.warn("Reject upload filename '{}' (path traversal)", patchFileName);
			x.close(x.sendPlainText(HttpResponseStatus.BAD_REQUEST, "illegal filename"));
			return;
		}
		//noinspection ResultOfMethodCallIgnored
		destFile.delete(); // run class 总是覆盖; skip result.
		if (fileUpload.renameTo(destFile)) {
			var path = destFile.toPath();
			var classBytes = Files.readAllBytes(path);
			var result = "";
			// 捕获 Throwable（含 defineClass 抛出的 ClassFormatError）确保异常时仍有 500 应答
			try {
				var classLoader = new BytecodeClassLoader();
				var loadClass = classLoader.defineClass(classBytes);
				if (Runnable.class.isAssignableFrom(loadClass)) {
					var instance = loadClass.getConstructor().newInstance();
					((Runnable)instance).run();
				} else if (Callable.class.isAssignableFrom(loadClass)) {
					var instance = loadClass.getConstructor().newInstance();
					result = String.valueOf(((Callable<?>)instance).call());
				} else {
					var mainMethod = loadClass.getMethod("main", String[].class);
					var args = decoder.isMultipart() ? getArgs(decoder) : getArgs(x);
					result = String.valueOf(mainMethod.invoke(null, (Object)args));
				}
			} catch (Throwable e) {
				logger.error("RunClassServer: run failed, file='{}'", patchFileName, e);
				x.close(x.sendPlainText(HttpResponseStatus.INTERNAL_SERVER_ERROR, "run failed: " + e));
				return;
			}
			logger.info("RunClassServer: authorized run from {}, file='{}'",
					x.channel().remoteAddress(), patchFileName);
			x.close(x.sendPlainText(HttpResponseStatus.OK, result));
			return;
		}
		x.close(x.sendPlainText(HttpResponseStatus.BAD_REQUEST, "Bad Request"));
	}

	private static String [] getArgs(HttpExchange x) {
		var args = new ArrayList<String>();
		var queryMap = x.queryMap();
		for (int i = 0; ; i++) {
			var value = queryMap.get("arg" + i);
			if (value == null)
				return args.toArray(new String[0]);
			args.add(value);
		}
	}

	private static String [] getArgs(InterfaceHttpPostRequestDecoder decoder) throws IOException {
		var args = new ArrayList<String>();
		for (int i = 0; ; i++) {
			var httpData = decoder.getBodyHttpData("arg" + i);
			if (!(httpData instanceof Attribute))
				return args.toArray(new String[0]);
			args.add(((Attribute)httpData).getValue());
		}
	}

	static class BytecodeClassLoader extends ClassLoader {
		public Class<?> defineClass(byte[] bytecode) {
			// 核心方法：将字节数组转换为Class对象
			return defineClass(null, bytecode, 0, bytecode.length);
		}
	}
}

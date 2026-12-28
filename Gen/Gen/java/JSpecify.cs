using System.Collections.Concurrent;
using System.IO;

namespace Zeze.Gen.java
{
    /// <summary>
    /// JSpecify 空安全注解的生成支持。
    /// 生成包统一发 package-info.java（@NullMarked，非空为默认）；生成代码中真正可空的返回
    /// （dynamic 工厂兜底 return null、表格 getReadOnly 转发 TableX.get）标 @Nullable。
    /// 文件头不再压制 "NullableProblems"，生成代码自身保持 null 检查干净。
    /// </summary>
    public static class JSpecify
    {
        public const string NullableImport = "import org.jspecify.annotations.Nullable;";

        // 同一 (space, baseDir) 只写一次；OpenStreamWriter 自身也按全路径去重，这里是省掉重复开销。
        static readonly ConcurrentDictionary<string, bool> PackageInfos = new(Program.PathComparer);

        /// <summary>
        /// 为生成目录下的包写 package-info.java（@NullMarked）。
        /// baseDir 必须是生成目录（GenDir/CommonDir）；SrcDir 是用户骨架领地，不要传进来。
        /// 必须走 Program.OpenStreamWriter 注册进 Outputs，否则会被 GenDir 的过期文件清理删除。
        /// </summary>
        public static void GenPackageInfo(ModuleSpace space, string baseDir)
        {
            string fullDir = Path.GetFullPath(space.GetFullPath(baseDir));
            if (false == PackageInfos.TryAdd(fullDir, true))
                return;

            var sw = Program.OpenStreamWriter(Path.Combine(fullDir, "package-info.java"));
            if (sw == null)
                return;

            sw.WriteLine("// auto-generated @formatter:off");
            sw.WriteLine("@NullMarked");
            sw.WriteLine("package " + space.Path() + ";");
            sw.WriteLine();
            sw.WriteLine("import org.jspecify.annotations.NullMarked;");
        }

        /// <summary>
        /// 在限定类型名的最后一段上放 @Nullable，返回可直接作为返回类型使用的字符串。
        /// javac 规则：type-use 注解不能写在整个限定名之前（@Nullable a.b.C 非法），
        /// 必须贴在最后一段（a.b.@Nullable C）；简单名则直接前置。
        /// </summary>
        public static string NullableOnLastName(string qualifiedType)
        {
            int genericStart = qualifiedType.IndexOf('<');
            int lastDot = genericStart >= 0
                ? qualifiedType.LastIndexOf('.', genericStart)
                : qualifiedType.LastIndexOf('.');
            if (lastDot < 0)
                return "@Nullable " + qualifiedType;
            return qualifiedType.Substring(0, lastDot + 1) + "@Nullable " + qualifiedType.Substring(lastDot + 1);
        }
    }
}

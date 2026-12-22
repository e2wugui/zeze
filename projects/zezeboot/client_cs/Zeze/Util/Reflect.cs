using System;
using System.Collections.Generic;
using System.Reflection;
using Zeze.Transaction;

namespace Zeze.Util
{
    public class Reflect
    {
        public Dictionary<string, MethodInfo> Methods { get; } = new Dictionary<string, MethodInfo>();

        public static Type GetType(string className)
        {
            foreach (var assembly in AppDomain.CurrentDomain.GetAssemblies())
            {
                try
                {
                    var type = assembly.GetType(className);
                    if (type != null)
                        return type;
                }
                catch (Exception)
                {
                    // ignored
                }
            }
            throw new Exception($"{className} Not Found.");
        }

        public Reflect(IReflect type)
        {
            foreach (var m in type.GetMethods(BindingFlags.Instance | BindingFlags.NonPublic | BindingFlags.Public))
            {
                if (m.Name.StartsWith("Process")) // 只有协议处理函数能配置TransactionLevel
                    Methods.Add(m.Name, m);
            }
        }

        // ReSharper disable UnusedParameter.Global
        public TransactionLevel GetTransactionLevel(string methodName, TransactionLevel def)
        {
            return TransactionLevel.None;
        }
        // ReSharper restore UnusedParameter.Global

        public DispatchMode GetDispatchMode(string methodName, DispatchMode def)
        {
            if (Methods.TryGetValue(methodName, out var method))
            {
                var annotation = method.GetCustomAttribute<DispatchModeAttribute>();
                if (annotation != null)
                    return annotation.Mode;
            }
            return def;
        }

        public static string GetStableName(Type type)
        {
            if (type.IsGenericType)
            {
                throw new Exception($"Unsupported Generic Type {type.FullName}");
            }

            // 支持的 Zeze/Gen/Types/ 类型。
            // 必须是xml中定义Bean.Variable.Type的名字。
            if (type == typeof(bool))
                return "bool";
            if (type == typeof(byte))
                return "byte";
            if (type == typeof(short))
                return "short";
            if (type == typeof(int))
                return "int";
            if (type == typeof(long))
                return "long";

            if (type == typeof(float))
                return "float";
            if (type == typeof(double))
                return "double";

            if (type == typeof(Net.Binary))
                return "binary";
            if (type == typeof(string))
                return "string";

            if (typeof(Serialize.Serializable).IsAssignableFrom(type))
                return type.FullName;

            // Serializable已经处理了下面这两种情况，不会执行到这里，写在这里，明确一下类型。
            /*
            if (type.IsAssignableTo(typeof(Zeze.Transaction.Bean)))
                return type.FullName;
            if (type.IsAssignableTo(typeof(Zeze.Raft.RocksRaft.Bean)))
                return type.FullName;
            */

            throw new Exception($"Unsupported type {type.FullName}");
        }
    }
}

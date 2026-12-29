package Zeze.Metadata;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import Zeze.Metadata.DynamicRegistry.Binding;
import Zeze.Metadata.Schema.BeanDef;
import Zeze.Metadata.Schema.CollectionRef;
import Zeze.Metadata.Schema.Definition;
import Zeze.Metadata.Schema.DynamicDef;
import Zeze.Metadata.Schema.Extension;
import Zeze.Metadata.Schema.GridRef;
import Zeze.Metadata.Schema.MapRef;
import Zeze.Metadata.Schema.Ref;
import Zeze.Metadata.Schema.Scalar;
import Zeze.Metadata.Schema.TableDef;
import Zeze.Metadata.Schema.TypeRef;
import Zeze.Util.LongHashMap;
import org.jspecify.annotations.Nullable;

/** One traversal per assembly. Mark the definition before following recursive edges. */
final class SchemaBuilder {
	private final Schemas schemas;
	private final HashMap<String, Definition> visited = new HashMap<>();
	private final LongHashMap<BeanDef> ids = new LongHashMap<>();
	private final Declarations declarations;

	/** 持久化只采用显式声明，不能受同一进程内其他应用的注册顺序影响。 */
	static final class Declarations {
		private final IdentityHashMap<DynamicDef, LinkedHashSet<BeanDef>> extensions = new IdentityHashMap<>();
		private final HashMap<String, Definition> namesByType = new HashMap<>();

		void registerExtensions(List<Extension> registrations) {
			var definitions = new ArrayList<Binding>(registrations.size());
			var names = new HashMap<>(namesByType);
			for (var registration : registrations) {
				var extension = new Binding(
						Schema.requireStatic(registration.target(), "REGISTRY", DynamicRegistry.class),
						Schema.requireStatic(registration.candidate(), "SCHEMA", BeanDef.class));
				definitions.add(extension);
				for (Definition def : List.of(extension.target().schema, extension.candidate())) {
					if (names.computeIfAbsent(def.name(), ignored -> def) != def)
						throw new IllegalStateException("Conflicting schema definition " + def.name());
				}
			}
			DynamicRegistry.registerExtensions(definitions);
			namesByType.putAll(names);
			for (var extension : definitions)
				extensions.computeIfAbsent(extension.target().schema, ignored -> new LinkedHashSet<>())
						.add(extension.candidate());
		}
	}

	SchemaBuilder(Schemas schemas, Declarations declarations) {
		this.schemas = schemas;
		this.declarations = declarations;
	}

	void add(String name, TableDef table) {
		var key = visit(table.key(), null);
		var value = Schema.requireStatic(table.value(), "SCHEMA", BeanDef.class);
		visitBean(value);
		schemas.addTable(new Schemas.Table(name, key, value.name, table.version()));
	}

	private String visit(TypeRef type, Schemas.@Nullable Variable field) {
		return switch (type) {
			case Scalar(var name) -> name;
			case Ref(var target) -> switch (Schema.requireStatic(target, "SCHEMA", Definition.class)) {
				case BeanDef b -> {
					visitBean(b);
					yield b.name;
				}
				case DynamicDef d -> {
					if (field == null)
						throw new IllegalStateException("Invalid dynamic field " + d.name());
					visitDynamic(d, field);
					yield "dynamic";
				}
			};
			case CollectionRef(var name, var value) -> {
				if (field != null)
					field.valueName = visit(value, field);
				yield name;
			}
			case MapRef(var name, var key, var value) -> {
				if (field != null) {
					field.keyName = visit(key, null);
					field.valueName = visit(value, field);
				}
				yield name;
			}
			case GridRef(var rowKey, var colKey, var value) -> {
				if (field != null) {
					field.keyName = visit(rowKey, null) + "," + visit(colKey, null);
					field.valueName = visit(value, field);
				}
				yield "gtable";
			}
		};
	}

	private void visitDynamic(DynamicDef d, Schemas.Variable field) {
		boolean first = mark(d);
		var classes = first ? new IdentityHashMap<Class<?>, BeanDef>() : null;
		for (var c : d.candidates()) {
			var bean = Schema.requireStatic(c.target(), "SCHEMA", BeanDef.class);
			if (field.dynamicBeans.putIfAbsent(c.wireId(), bean.name) != null)
				throw new IllegalStateException("Duplicate candidate " + d.name());
			if (classes != null) {
				DynamicRegistry.validate(d, c.wireId(), bean);
				if (bean.bean != null && classes.put(bean.bean.type(), bean) != null
						|| bean.data != null && classes.put(bean.data.type(), bean) != null)
					throw new IllegalStateException("Duplicate candidate " + bean.name + " in " + d.name());
				visitBean(bean);
			}
		}
		var extensions = declarations.extensions.get(d);
		if (extensions != null) {
			for (var bean : extensions) {
				var existing = field.dynamicBeans.putIfAbsent(bean.typeId, bean.name);
				if (existing != null && !existing.equals(bean.name))
					throw new IllegalStateException("Conflicting candidate " + bean.name + " in " + d.name());
				if (first)
					visitBean(bean);
			}
		}
	}

	private boolean mark(Definition d) {
		var old = visited.putIfAbsent(d.name(), d);
		if (old != null && old != d || declarations.namesByType.getOrDefault(d.name(), d) != d)
			throw new IllegalStateException("Conflicting schema definition " + d.name());
		return old == null;
	}

	private void visitBean(BeanDef b) {
		if (!mark(b))
			return;
		if (!b.key && ids.putIfAbsent(b.typeId, b) != null)
			throw new IllegalStateException("Conflicting typeId " + b.typeId + " for " + b.name);
		var bean = new Schemas.Bean(b.name, b.key);
		schemas.addBean(bean);
		for (var f : b.fields) {
			var v = new Schemas.Variable();
			v.id = f.id();
			v.name = f.name();
			v.typeName = visit(f.type(), v);
			bean.addVariable(v);
		}
	}
}

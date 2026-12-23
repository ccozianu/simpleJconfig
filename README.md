# simpleJconfig — Simple Typed Configuration & Mutable Records for Java

[![Tests](https://github.com/ccozianu/simpleJconfig/actions/workflows/tests.yml/badge.svg?branch=main)](https://github.com/ccozianu/simpleJconfig/actions/workflows/tests.yml)
[![Coverage](https://raw.githubusercontent.com/ccozianu/simpleJconfig/badges/coverage.svg)](https://github.com/ccozianu/simpleJconfig/actions/workflows/tests.yml)

> *If you have a configuration problem and try to solve it with dependency injection (Spring, Guice, etc.), now you're likely to have two problems.*

**`simpleJconfig`** is a zero-runtime-dependency Java library for declaring **typed configurations**, **immutable value objects**, and **ergonomic mutable records** as plain Java interfaces — backed by a compile-time **JSR 269 annotation processor** (with a JDK 8+ reflective runtime fallback).

### Why `simpleJconfig`?

- **Zero runtime dependencies** — `simpleJconfig-minimal` compiles cleanly to **JDK 8+** with no third-party jars.
- **Zero-reflection compile-time codegen** — `@SimpleConfig` and `@SimpleRecord` generate plain, readable, JDK 8+ compatible Java classes (no Lombok compiler hacks, works out of the box in `javac`, Maven, and Eclipse `m2e-apt`).
- **Named / keyword construction & copy-with-modify** — every config and record gets a fluent keyword builder and `cloneBuilder()` (Java's missing `{ rec with field = newVal }`).
- **Real Java `default` methods as defaults** — use plain typed Java expressions (even referencing other properties in any order, evaluated safely with cycle detection), plus `@DefaultsToString`, `@DefaultsToInteger`, `@DefaultsToClass`, `@TransformBy`, and `@Derived`.
- **Ergonomic mutable records (`@SimpleRecord`)** — when Java `record` gets in your way (no defaults, no keyword constructors, `final` fields blocking `cell.solvedDepsCount++`), `@SimpleRecord` gives you direct mutable fields, default constructors, `@PostBuild` hooks, detached immutable `freeze()` snapshots, and **fail-fast `hashCode()`** that throws until frozen.

---

## 1. `@SimpleConfig` — Zero-Reflection Immutable (Read-Only) Objects

### Convention Mode (`I<Name>RO` or `I<Name>` -> `<Name>.builder()`, Recommended)

Declare a read-only interface prefixed with `I` (or `I...RO`, symmetric with `@SimpleRecord`):

```java
import me.mywiki.configurator.Derived;
import me.mywiki.configurator.Nullable;
import me.mywiki.configurator.PostBuild;
import me.mywiki.configurator.SimpleConfig;

@SimpleConfig
public interface IMyDbConfigRO { // or IMyDbConfig
    String jdbcUrl();
    String username();
    String password();
    @Nullable String replicaGroup();

    // Real Java default methods act as typed default values (order-independent!)
    default int maxOpenConnections() { return 10; }
    default Properties extraProperties() { return new Properties(); }

    // Computed methods excluded from fields, equals, hashCode, and toString
    @Derived
    default String summary() { return username() + "@" + jdbcUrl(); }

    @PostBuild
    default void validate() {
        if (maxOpenConnections() <= 0) {
            throw new IllegalArgumentException("maxOpenConnections must be > 0");
        }
    }
}
```

At compile time, `simpleJconfig-processor` generates the immutable **`MyDbConfig`** class (even when nested inside an outer class — no ugly `Outer_` or `Impl` suffix!) and **`MyDbConfigBuilder`**:

```java
MyDbConfig prod = MyDbConfig.builder()
        .jdbcUrl("jdbc:postgresql://prod-db:5432/app")
        .username("app_user")
        .password("secret")
        .maxOpenConnections(20)
        .done();

// Copy-with-modification ("rec with { jdbcUrl = ... }") — always available on MyDbConfig!
MyDbConfig standby = prod.cloneBuilder()
        .jdbcUrl("jdbc:postgresql://standby-db:5432/app")
        .done();
```

*(Note: `@SimpleConfig` and `@SimpleRecord` share the exact same builder, default, `@Nullable`, `@Derived`, `@TransformBy`, and `@PostBuild` pipeline — the only difference is that `@SimpleConfig` produces a **read-only** immutable object while `@SimpleRecord` enforces `I<Name>RO` and produces a **variable** mutable object with `freeze()` and fail-fast `hashCode()`. Legacy `@SimpleConfig` interfaces without an `I<Upper>` prefix continue generating `<FlatName>Impl` and `<FlatName>Builder` for full backward compatibility.)*

### Paired-Interface Mode (Classic Contract)

Prefer separating the reader and builder interfaces (the original `simpleJconfig` design)? Point `@SimpleConfig` at your builder interface and use `Configurator.builderFor(...)`:

```java
@SimpleConfig(builder = MyDbConfigBuilder.class)
public interface MyDbConfig {
    String jdbcUrl();
    String username();
    String password();
    @DefaultsToInteger(val = 10) int maxOpenConnections();
    MyDbConfigBuilder cloneBuilder();
}

public interface MyDbConfigBuilder {
    MyDbConfigBuilder jdbcUrl(String val);
    MyDbConfigBuilder username(String val);
    MyDbConfigBuilder password(String val);
    MyDbConfigBuilder maxOpenConnections(int max);
    MyDbConfig done();
}

// Uses generated zero-reflection factory via ClassValue<MethodHandle>,
// transparently falling back to ReflectiveConfigurator when APT is not used:
MyDbConfig cfg = Configurator.builderFor(MyDbConfig.class, MyDbConfigBuilder.class)
        .jdbcUrl("jdbc:postgresql://localhost:5432/dev")
        .username("dev")
        .password("dev")
        .done();
```

Value transformation functions (`@TransformBy(_fun = MyDecryptor.class)` implementing `Function<T, T>`) let you normalize, trim, or decrypt secrets automatically as values enter the builder.

---

## 2. `@SimpleRecord` — Mutable Records with `freeze()` & Fail-Fast `hashCode()`

Java `record`s are great for pure data tuples, but painful for algorithms and stateful domain objects: no default values, no keyword constructors, no copy-with-modify, and `final` fields mean you can't even write `cell.solvedDepsCount++`.

With `@SimpleRecord`, you declare a read-only interface following the mandatory **`I<Name>RO`** convention:

```java
import java.util.ArrayList;
import java.util.List;
import me.mywiki.configurator.Derived;
import me.mywiki.configurator.Nullable;
import me.mywiki.configurator.PostBuild;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToClass;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
import me.mywiki.configurator.SimpleRecord;

@SimpleRecord
public interface ICellRO {
    int row();
    int col();
    @DefaultsToInteger(val = 1) int weight();
    @DefaultsToClass(val = ArrayList.class) List<String> deps();
    default int solvedDepsCount() { return 0; }
    int[] coords();
    @Nullable String note(); // explicitly optional/nullable; all other fields must be assigned & non-null

    @Derived
    default String key() { return row() + ":" + col(); }

    // Optional on the RO interface (always generated on Cell regardless)
    CellBuilder cloneBuilder();
    ICellRO freeze();

    // Runs on the partially constructed builder AFTER all defaults are populated,
    // and BEFORE final completeness/non-null validation constructs Cell!
    @PostBuild
    static void init(CellBuilder b) {
        if ((!b.isCoordsSet() || b.coords() == null) && b.isRowSet() && b.isColSet()) {
            b.coords(new int[] { b.row(), b.col() });
        }
    }

    @PostBuild
    default void validate() {
        if (weight() < 0) {
            throw new IllegalArgumentException("weight must be >= 0");
        }
    }
}
```

The processor generates **`Cell`** (implementing `ICellRO`) and **`CellBuilder`**:

```java
// 1. Keyword construction via builder (illegal states are unrepresentable!)
//    If any non-@Nullable field is still unassigned or null after defaults + @PostBuild,
//    done() throws MissingPropertyException BEFORE Cell is ever allocated.
Cell cell = Cell.builder()
        .row(3)
        .col(7)
        .done();

// 2. Direct mutable field access + record-style getters + void JavaBean setters
cell.solvedDepsCount++;
cell.deps.add("upstream");
cell.setWeight(5);
assert cell.solvedDepsCount() == 1;

// 3. Copy-with-modification (re-runs @PostBuild on the builder)
Cell shifted = cell.cloneBuilder().col(8).coords(null).done();

// 4. Fail-fast hashCode() prevents mutable keys in HashSet / HashMap!
// cell.hashCode(); // -> throws IllegalStateException("Cannot call hashCode() on mutable Cell; call freeze() first")

// 5. Freeze into a detached immutable ICellRO snapshot when you need immutability or hashing
ICellRO frozen = cell.freeze();          // defensive unmodifiable copies for List/Set/Map & primitive arrays
Set<ICellRO> visited = new HashSet<>();
visited.add(frozen);                     // safe! value-based hashCode() & symmetric equals()
```

*(Note: `new Cell()` is also generated and runs through the exact same validated builder pipeline — succeeding whenever defaults and `@PostBuild` cover all non-`@Nullable` fields, and failing fast with `MissingPropertyException` otherwise.)*

### Algebraic Sum Types with Sealed Interfaces (Java 21+)

Combine `sealed interface` with `@SimpleRecord` on `non-sealed` `I*RO` variants for exhaustive `switch` pattern matching across both mutable and frozen instances:

```java
public sealed interface CellState permits CellState.ISolvedRO, CellState.IPendingDepsRO {

    @SimpleRecord
    non-sealed interface ISolvedRO extends CellState {
        int value();
    }

    @SimpleRecord
    non-sealed interface IPendingDepsRO extends CellState {
        @DefaultsToClass(val = ArrayList.class) List<String> deps();
        default int solvedDepsCount() { return 0; }
    }
}

// Exhaustive switch — no default branch required!
String describe(CellState state) {
    return switch (state) {
        case CellState.ISolvedRO s -> "solved=" + s.value();
        case CellState.IPendingDepsRO p -> "pending=" + p.solvedDepsCount();
    };
}
```

---

## 3. Artifacts & Maven Setup

`simpleJconfig` is structured as a dual-target Maven reactor so both legacy JDK 8+ projects and modern JDK 17–25+ projects get clean, minimal artifacts:

| Artifact | Target Bytecode | Runtime Dependencies | Use Case |
| :--- | :--- | :--- | :--- |
| `me.mywiki:simpleJconfig-minimal` | `--release 8` | **None** | Runtime annotations (`@SimpleConfig`, `@SimpleRecord`, `@PostBuild`, `@Derived`), `Configurator`, and `ReflectiveConfigurator` for JDK 8+ projects (including non-APT usage). |
| `me.mywiki:simpleJconfig-processor` | `--release 17` *(emits JDK 8+ source)* | **None** | Compile-time JSR 269 annotation processor for `@SimpleConfig` and `@SimpleRecord`. |
| `me.mywiki:simpleJconfig` (`pom`) | JDK 17+ | `minimal` + `processor` | Convenience bundle combining both modules. |
| `me.mywiki:simpleJconfig-examples` | `--release 17` | Test-only | End-to-end Maven APT examples & integration tests. |

### Recommended Maven Configuration (Java 17–25+ & Eclipse `m2e-apt`)

> **Java 23+ note:** Starting in JDK 23, `javac` no longer executes annotation processors from the regular classpath implicitly. Declaring `simpleJconfig-processor` inside `<annotationProcessorPaths>` keeps the processor off your runtime classpath and works cleanly across Java 17–25 and Eclipse.

```xml
<dependencies>
  <dependency>
    <groupId>me.mywiki</groupId>
    <artifactId>simpleJconfig-minimal</artifactId>
    <version>0.4.0-SNAPSHOT</version>
  </dependency>
</dependencies>

<build>
  <plugins>
    <plugin>
      <groupId>org.apache.maven.plugins</groupId>
      <artifactId>maven-compiler-plugin</artifactId>
      <version>3.14.0</version>
      <configuration>
        <annotationProcessorPaths>
          <path>
            <groupId>me.mywiki</groupId>
            <artifactId>simpleJconfig-processor</artifactId>
            <version>0.4.0-SNAPSHOT</version>
          </path>
        </annotationProcessorPaths>
      </configuration>
    </plugin>
  </plugins>
</build>
```

### JDK 8+ Reflective-Only Usage (No Annotation Processing)

If your project runs on Java 8–16 or prefers not to enable APT, depend only on `me.mywiki:simpleJconfig-minimal` and use `ReflectiveConfigurator.configBuilderFor(MyConfig.class, MyConfigBuilder.class)` (or `Configurator.builderFor(...)`).

---

## Building from Source

Requires JDK 17+ and Maven 3.9+:

```bash
mvn clean test
```

To install the `0.4.0-SNAPSHOT` artifacts into your local `~/.m2` repository:

```bash
mvn clean install
```

## License

[Apache License, Version 2.0](https://www.apache.org/licenses/LICENSE-2.0.txt)

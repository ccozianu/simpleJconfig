# simpleJconfig — Simple Typed Configuration & Mutable Records for Java

[![Tests](https://github.com/ccozianu/simpleJconfig/actions/workflows/tests.yml/badge.svg?branch=main)](https://github.com/ccozianu/simpleJconfig/actions/workflows/tests.yml)
[![Coverage](https://raw.githubusercontent.com/ccozianu/simpleJconfig/badges/coverage.svg)](https://github.com/ccozianu/simpleJconfig/actions/workflows/tests.yml)

> *If you have a configuration problem and try to solve it with dependency injection (Spring, Guice, etc.), now you're likely to have two problems.*

**`simpleJconfig`** is a zero-runtime-dependency Java library for declaring **typed configurations**, **immutable value objects**, and **ergonomic mutable records** as plain Java interfaces — backed by a compile-time **JSR 269 annotation processor** (tested continuously on both `javac` and Eclipse `ecj`, with a JDK 8+ reflective runtime fallback).

### Why `simpleJconfig`?

- **Zero runtime dependencies** — `simpleJconfig-minimal` compiles cleanly to **JDK 8+** with no third-party jars.
- **Zero-reflection compile-time codegen** — `@SimpleConfig` and `@SimpleRecord` generate plain, readable, JDK 8+ compatible Java classes (no Lombok compiler hacks, works out of the box in `javac`, Maven, and Eclipse `m2e-apt`).
- **Collision-free `Sjc<TopLevel>` shadow namespaces** — every compilation unit `Foo.java` emits a single owned shadow file `SjcFoo.java` in the same package (mirroring nested enclosing types as `Sjc<Enclosing>` static containers and nesting `<Name>.Builder` inside `<Name>`). One `import static my.pkg.SjcFoo.*;` brings `<Name>.builder()` directly into scope while keeping sibling files (`Part1` vs `Part2`) completely isolated.
- **Named / keyword construction & copy-with-modify** — every config and record gets `<Name>.builder()` and `cloneBuilder()` (Java's missing `{ rec with field = newVal }`).
- **Real Java `default` methods as defaults** — use plain typed Java expressions (even referencing other properties in any order, evaluated safely with cycle detection), plus `@DefaultsToString`, `@DefaultsToInteger`, `@DefaultsToClass`, `@TransformBy`, and `@Derived`.
- **Ergonomic mutable records (`@SimpleRecord`)** — when Java `record` gets in your way (no defaults, no keyword constructors, `final` fields blocking `cell.solvedDepsCount++`), `@SimpleRecord` gives you direct mutable fields, default constructors, `@PostBuild` hooks, **object identity `equals`/`hashCode`** on mutable instances, detached immutable `freeze()` snapshots with **value-based `equals`/`hashCode`**, and cycle-safe `toString()`.
- **Fine-grained `toString` / `equals` control** — `@ExcludeFromToString` and `@ExcludeFromEquals` (which also excludes from `hashCode()` to uphold the contract) let you omit secrets, caches, or graph back-edges, while `ToStringSupport` prevents `StackOverflowError` on cyclic object graphs.

---

## 1. `@SimpleConfig` — Zero-Reflection Immutable (Read-Only) Objects

### Convention Mode (`I<Name>RO` or `I<Name>` -> `<Name>.builder()`, Recommended)

Declare a read-only interface prefixed with `I` (or `I...RO`, symmetric with `@SimpleRecord`), either top-level or grouped inside an outer holder class:

```java
package my.app;

import static my.app.SjcIMyDbConfigRO.*;

import java.util.Properties;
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

At compile time, `simpleJconfig-processor` generates `SjcIMyDbConfigRO.MyDbConfig` with nested `MyDbConfig.Builder`:

```java
import static my.app.SjcIMyDbConfigRO.*;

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

### Grouping Multiple Types Inside an Outer Class (Shadow Hierarchy)

When interfaces are nested inside an outer class (for example `Day07DataStructures`), all generated `@SimpleConfig` and `@SimpleRecord` types for that file are emitted together into `SjcDay07DataStructures.java`:

- `Day07DataStructures.ISolvingContextRO` -> `SjcDay07DataStructures.SolvingContext` (and `SolvingContext.Builder`)
- `Day07DataStructures.CellState.ISolvedRO` -> `SjcDay07DataStructures.SjcCellState.Solved` (and `Solved.Builder`)

Another file in the **same package** (say `Day07Part2.java`) can define its own `ICellRO` and `ISolvingContextRO` inside `SjcDay07Part2.java` with zero package-level collisions — each consumer simply imports `import static ...SjcDay07DataStructures.*;` or `import static ...SjcDay07Part2.*;`.

### Paired-Interface Mode (Classic Contract)

Prefer separating the reader and builder interfaces (the original `simpleJconfig` design)? Point `@SimpleConfig` at your builder interface and use `Configurator.configBuilderFor(...)`:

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
MyDbConfig cfg = Configurator.configBuilderFor(MyDbConfig.class, MyDbConfigBuilder.class)
        .jdbcUrl("jdbc:postgresql://localhost:5432/dev")
        .username("dev")
        .password("dev")
        .done();
```

Value transformation functions (`@TransformBy(_fun = MyDecryptor.class)` implementing `Function<I, O>`) let you normalize, trim, or decrypt secrets automatically as values enter the builder.

---

## 2. `@SimpleRecord` — Mutable Records with `freeze()` & Fail-Fast `hashCode()`

Java `record`s are great for pure data tuples, but painful for algorithms and stateful domain objects: no default values, no keyword constructors, no copy-with-modify, and `final` fields mean you can't even write `cell.solvedDepsCount++`.

With `@SimpleRecord`, you declare a read-only interface following the mandatory **`I<Name>RO`** convention:

```java
package my.algo;

import static my.algo.SjcGraphTypes.*;

import java.util.ArrayList;
import java.util.List;
import me.mywiki.configurator.Derived;
import me.mywiki.configurator.Nullable;
import me.mywiki.configurator.PostBuild;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToClass;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
import me.mywiki.configurator.SimpleRecord;

public class GraphTypes {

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

        // Optional on the RO interface (always generated on Cell and frozen snapshots regardless)
        Cell.Builder cloneBuilder();
        ICellRO freeze();

        // Runs on the partially constructed builder AFTER all defaults are populated,
        // and BEFORE final completeness/non-null validation constructs Cell!
        @PostBuild
        static void init(Cell.Builder b) {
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
}
```

The processor generates `SjcGraphTypes.Cell` (implementing `ICellRO`) with nested `Cell.Builder`:

```java
import static my.algo.SjcGraphTypes.*;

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

// 4. Mutable records use Object identity equals() and hashCode()!
//    Safe in HashMap/HashSet by identity; never equals a different instance or a frozen snapshot.

// 5. Freeze into a detached immutable ICellRO snapshot to acquire value semantics
ICellRO frozen = cell.freeze();          // defensive unmodifiable copies for List/Set/Map & primitive arrays
Set<ICellRO> visited = new HashSet<>();
visited.add(frozen);                     // value-based hashCode() & symmetric equals() across frozen snapshots

// 6. Cycle-safe toString() out of the box (plus @ExcludeFromToString / @ExcludeFromEquals for back-edges)
```

### Attaching Methods with `@InstanceMethod` (Explicit `self`)

Need helper logic with direct, cast-free access to mutable fields (or want to override `toString`/`equals`/`hashCode` on the generated class without editing generated files)? Annotate a `static` (non-`private`) method whose first parameter is the generated concrete class:

```java
@SimpleRecord
public interface ICellRO {
    String name();
    default int solvedDepsCount() { return 0; }

    @InstanceMethod
    static void solvedDependency(Cell self, Cell dep) {
        self.solvedDepsCount++; // direct mutable field access, zero casts
    }

    @InstanceMethod
    static String toString(Cell self) {
        return self.name + "(" + self.solvedDepsCount + ")";
    }
}
```

The processor emits forwarding instance methods directly on `Cell`:

```java
public void solvedDependency(Cell dep) {
    ICellRO.solvedDependency(this, dep);
}

@java.lang.Override
public java.lang.String toString() {
    return ICellRO.toString(this);
}
```

Generic interfaces repeat their type parameters as leading method type parameters (any trailing method type parameters are preserved on the generated instance method). Frozen `_Frozen` snapshots are a separate immutable type and retain their generated value-based `toString`/`equals`/`hashCode`. (If a method should work across *both* mutable and frozen `ICellRO` instances without coupling the interface to `Cell`, use a plain Java `default` method.)

### Algebraic Sum Types with Sealed Interfaces (Java 21+)

Combine `sealed interface` with `@SimpleRecord` / `@SimpleConfig` on `non-sealed` `I*RO` variants for exhaustive `switch` pattern matching across both mutable and frozen instances:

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
| `me.mywiki:simpleJconfig-minimal` | `--release 8` | **None** | Runtime annotations (`@SimpleConfig`, `@SimpleRecord`, `@PostBuild`, `@Nullable`, `@Derived`), `Configurator`, and `ReflectiveConfigurator` for JDK 8+ projects (including non-APT usage). |
| `me.mywiki:simpleJconfig-processor` | `--release 17` *(emits JDK 8+ source)* | **None** | Unified compile-time JSR 269 annotation processor for `@SimpleConfig` and `@SimpleRecord`. |
| `me.mywiki:simpleJconfig` (`pom`) | JDK 17+ | `minimal` + `processor` | Convenience bundle combining both modules. |
| `me.mywiki:simpleJconfig-examples` | `--release 17` | Test-only | End-to-end Maven APT examples & integration tests. |

### Recommended Maven Configuration (Java 17–25+ & Eclipse `m2e-apt`)

> **Java 23+ note:** Starting in JDK 23, `javac` no longer executes annotation processors from the regular classpath implicitly. Declaring `simpleJconfig-processor` inside `<annotationProcessorPaths>` keeps the processor off your runtime classpath and works cleanly across Java 17–25 and Eclipse.

```xml
<properties>
  <simplejconfig.version>0.5.0-SNAPSHOT</simplejconfig.version>
  <m2e.apt.activation>jdt_apt</m2e.apt.activation>
</properties>

<dependencies>
  <dependency>
    <groupId>me.mywiki</groupId>
    <artifactId>simpleJconfig-minimal</artifactId>
    <version>${simplejconfig.version}</version>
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
            <version>${simplejconfig.version}</version>
          </path>
        </annotationProcessorPaths>
      </configuration>
    </plugin>
  </plugins>
</build>
```

### JDK 8+ Reflective-Only Usage (No Annotation Processing)

If your project runs on Java 8–16 or prefers not to enable APT, depend only on `me.mywiki:simpleJconfig-minimal` and use `ReflectiveConfigurator.configBuilderFor(MyConfig.class, MyConfigBuilder.class)` (or `Configurator.configBuilderFor(...)`).

---

## Building from Source

Requires JDK 17+ and Maven 3.9+ (the reactor version is controlled from a single `<revision>` property in the root `pom.xml`):

```bash
mvn clean verify
```

To install the artifacts into your local `~/.m2` repository:

```bash
mvn clean install
```

## License

[Apache License, Version 2.0](https://www.apache.org/licenses/LICENSE-2.0.txt)

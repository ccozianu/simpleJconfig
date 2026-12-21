package me.mywiki.configurator.tests;


import static org.junit.Assert.*;

import java.util.function.Function;

import static org.hamcrest.core.Is.*;

import org.hamcrest.core.StringContains;
import org.junit.Test;
import org.junit.experimental.categories.Categories.ExcludeCategory;

import me.mywiki.configurator.ReflectiveConfigurator;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToString;
import me.mywiki.configurator.ReflectiveConfigurator.TransformBy;
import me.mywiki.configurator.ReflectiveConfigurator.MissingPropertyException;

public class ReflectiveConfiguratorTests {

    /**
     * basic configuration
     */
    public static interface Configuration1 {
        
        public String property1();
        
        public int property2();
        
        public Builder cloneBuilder();
        
        public static interface Builder {
            public Builder property1(String v);
            public Builder property2(int v);
            public Configuration1 done();
        }
    }
    
    /**
     * basic test:
     * - we can assign value and read them back,
     * - hashCode() and equals() are implemented correctly
     */
    @Test
    public void testBasic() {
        Configuration1 config11= ReflectiveConfigurator.configBuilderFor( Configuration1.class, Configuration1.Builder.class)
                                .property1("value1")
                                .property2(5)
                                .done();
        assertThat(config11.property1(), is("value1"));
        assertThat(config11.property2(), is(5));
        
        Configuration1 config12= config11.cloneBuilder()
                                         .property2(3)
                                         .done();
        
        assertThat(config12.property1(), is("value1"));
        assertThat(config12.property2(), is(3));
        
        // also make sure that in the process of cloning we don't side effect the original
        assertThat(config11.property2(), is(5));
        
        //let's create another object, identicat with 11, check that hashCode and equas
        Configuration1 config13= config12.cloneBuilder().property2(5).done();
        assertThat(config11, is(config13));
        assertThat(config11.hashCode(), is( config13.hashCode()));
        //
    }
    
    /**
     * Test that we throw on missing values
     */
    @Test( expected = MissingPropertyException.class )
    public void testMissingPropertiesAreThrown() {
        //this should throw
        ReflectiveConfigurator.configBuilderFor( Configuration1.class, Configuration1.Builder.class)
                .property1("value1")
                .done();   
    }
    
    interface InvalidTestBuilder {
        String invalid(String x);
    }
    
    @Test ( expected = RuntimeException.class)
    public void testInvalidBuilderThrows() {
        ReflectiveConfigurator.configBuilderFor(Configuration1.class, InvalidTestBuilder.class);
    }

    /**
     * Reader/builder pair where method names line up but the setter
     * parameter type doesn't match the getter return type.
     */
    public static interface MismatchedTypesConfig {
        String property1();
        int property2();

        public static interface Builder {
            // wrong: takes int instead of String
            Builder property1(int v);
            Builder property2(int v);
            MismatchedTypesConfig done();
        }
    }

    @Test ( expected = RuntimeException.class )
    public void testMismatchedSetterTypeThrows() {
        ReflectiveConfigurator.configBuilderFor(
            MismatchedTypesConfig.class, MismatchedTypesConfig.Builder.class);
    }

    /**
     * Test that a value set in the builder (at compile time)
     * is transformed by a function, at runtime
     */
    public static interface Configuration2 {
        int intVal1();
        String strVal2();
        
        /**
         * this tests that the config framework applies a transformation
         */
        @TransformBy(_fun = TestTransformer.class)
        String transformedVal();
        
        static class TestTransformer implements Function<Object, Object> { @Override public Object apply(Object t) {
                return t+"." + t;
        }}
        
        public static interface Builder {
            Builder intVal1(int val_);
            Builder strVal2(String val_);
            
            Builder transformedVal( String val_);
            Configuration2 done();
        }
    }
    
    @Test
    public void testTransformAnnotation() {

        Configuration2 config2= ReflectiveConfigurator.configBuilderFor( Configuration2.class, Configuration2.Builder.class)
                                .intVal1(1)
                                .strVal2("val2")
                                .transformedVal("val2")
                                .done();
        assertThat(config2.intVal1(), is(1));
        assertThat(config2.strVal2(), is("val2"));
        assertThat(config2.transformedVal(), is("val2.val2"));
        String ts = config2.toString();
        assertThat(ts, StringContains.containsString("intVal1=1"));
        assertThat(ts, StringContains.containsString("transformedVal=val2.val2"));
        assertThat(ts, StringContains.containsString("strVal2=val2"));
    }


    /**
     * Reader declares defaults via @DefaultsToString / @DefaultsToInteger.
     * The builder leaves those properties unset; the framework should fall back
     * to the annotated defaults instead of throwing MissingPropertyException.
     */
    public static interface ConfigWithDefaults {
        @DefaultsToString(val = "localhost")
        String host();

        @DefaultsToInteger(val = 5432)
        int port();

        String username();

        public static interface Builder {
            Builder host(String v);
            Builder port(int v);
            Builder username(String v);
            ConfigWithDefaults done();
        }
    }

    @Test
    public void testDefaultsAnnotationsAreApplied() {
        ConfigWithDefaults cfg = ReflectiveConfigurator
                .configBuilderFor(ConfigWithDefaults.class, ConfigWithDefaults.Builder.class)
                .username("admin")
                .done();

        assertThat(cfg.username(), is("admin"));
        assertThat(cfg.host(), is("localhost"));
        assertThat(cfg.port(), is(5432));
    }

    public static interface DistinctConfigA {
        String name();
        interface Builder {
            Builder name(String v);
            DistinctConfigA done();
        }
    }

    public static interface DistinctConfigB {
        String name();
        interface Builder {
            Builder name(String v);
            DistinctConfigB done();
        }
    }

    @Test
    public void testBuilderObjectMethodsAndCrossTypeEquals() {
        DistinctConfigA.Builder ba = ReflectiveConfigurator.configBuilderFor(DistinctConfigA.class, DistinctConfigA.Builder.class);
        assertNotNull(ba.toString());
        assertTrue(ba.equals(ba));
        assertFalse(ba.equals(new Object()));
        ba.hashCode();

        DistinctConfigA a = ba.name("same").done();
        DistinctConfigB b = ReflectiveConfigurator.configBuilderFor(DistinctConfigB.class, DistinctConfigB.Builder.class)
                .name("same")
                .done();
        assertFalse("Unrelated config interfaces must not be equal", a.equals(b));
    }
}

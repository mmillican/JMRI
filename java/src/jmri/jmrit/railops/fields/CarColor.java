package jmri.jmrit.railops.fields;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import jmri.jmrit.operations.rollingstock.cars.Car;

/**
 * Reads and writes a car's color on any supported JMRI release. JMRI 5.16 and earlier call the
 * accessors {@code getColor}/{@code setColor}; later releases renamed them to
 * {@code getColorName}/{@code setColorName} with no alias, so the add-on JAR finds whichever pair
 * the running JMRI has.
 */
public final class CarColor {

    private static final MethodHandle GET = find("getColorName", "getColor", MethodType.methodType(String.class));
    private static final MethodHandle SET = find("setColorName", "setColor",
            MethodType.methodType(void.class, String.class));

    private CarColor() {
    }

    public static String get(Car car) {
        try {
            return (String) GET.invoke(car);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    public static void set(Car car, String color) {
        try {
            SET.invoke(car, color);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    private static MethodHandle find(String name, String oldName, MethodType type) {
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        try {
            return lookup.findVirtual(Car.class, name, type);
        } catch (NoSuchMethodException e) {
            try {
                return lookup.findVirtual(Car.class, oldName, type);
            } catch (NoSuchMethodException | IllegalAccessException e2) {
                throw new ExceptionInInitializerError(e2);
            }
        } catch (IllegalAccessException e) {
            throw new ExceptionInInitializerError(e);
        }
    }
}

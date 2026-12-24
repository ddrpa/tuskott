package cc.ddrpa.tuskott.core.event;

import java.lang.reflect.Method;

public record TuskottEventCallback(Object bean,
                                   Method method) {

}

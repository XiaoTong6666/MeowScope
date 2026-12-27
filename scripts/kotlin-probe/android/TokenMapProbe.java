package probe;

import java.lang.reflect.Field;
import java.util.TreeMap;
import org.jetbrains.kotlin.KtNodeTypes;
import org.jetbrains.kotlin.com.intellij.psi.tree.IElementType;
import org.jetbrains.kotlin.kmp.utils.PsiTokenUtilsKt;

/** Compare all node IDs against an unmodified host compiler, without assuming reflection order. */
public final class TokenMapProbe {
    public static void main(String[] args) throws Exception {
        TreeMap<String, Integer> ids = new TreeMap<>();
        for (Field field : KtNodeTypes.class.getDeclaredFields()) {
            if (!field.isAnnotationPresent(Deprecated.class)) {
                ids.put(field.getName(), PsiTokenUtilsKt.kmpId((IElementType) field.get(null)));
            }
        }
        ids.forEach((name, id) -> System.out.println("TOKEN=" + name + ":" + id));
        System.out.println("TOKEN_COUNT=" + ids.size());
    }
}

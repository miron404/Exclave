import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

/**
 * Keep AndroidX's pre-API-33 RECEIVER_NOT_EXPORTED permission check intact
 * while migrating the permission name in the app manifest. Instrument the
 * dependency before D8/R8, including literals inlined by javac and string
 * concatenation recipes. No receiver flags or permission checks are changed.
 */
abstract class ReceiverPermissionVisitor :
    AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData): Boolean =
        classData.className == "androidx.core.content.ContextCompat" ||
            classData.className.startsWith("androidx.core.content.ContextCompat\$")

    override fun createClassVisitor(
        classContext: ClassContext,
        nextClassVisitor: ClassVisitor,
    ): ClassVisitor = object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
        private var replacements = 0

        private fun rename(value: Any?): Any? {
            if (value is String && value.contains(OLD_SUFFIX)) {
                replacements++
                return value.replace(OLD_SUFFIX, NEW_SUFFIX)
            }
            return value
        }

        override fun visitField(
            access: Int, name: String, descriptor: String, signature: String?, value: Any?,
        ): FieldVisitor? = super.visitField(access, name, descriptor, signature, rename(value))

        override fun visitMethod(
            access: Int, name: String, descriptor: String, signature: String?,
            exceptions: Array<out String>?,
        ): MethodVisitor? {
            val delegate = super.visitMethod(access, name, descriptor, signature, exceptions)
                ?: return null
            return object : MethodVisitor(Opcodes.ASM9, delegate) {
                override fun visitLdcInsn(value: Any?) {
                    super.visitLdcInsn(rename(value))
                }

                override fun visitInvokeDynamicInsn(
                    name: String, descriptor: String, bootstrapMethodHandle: Handle,
                    vararg bootstrapMethodArguments: Any,
                ) {
                    super.visitInvokeDynamicInsn(
                        name, descriptor, bootstrapMethodHandle,
                        *bootstrapMethodArguments.map { rename(it)!! }.toTypedArray(),
                    )
                }
            }
        }

        override fun visitEnd() {
            if (classContext.currentClassData.className == "androidx.core.content.ContextCompat") {
                check(replacements > 0) {
                    "AndroidX receiver permission implementation changed; review migration before building"
                }
            }
            super.visitEnd()
        }
    }

    private companion object {
        const val OLD_SUFFIX = ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        const val NEW_SUFFIX = ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION_V2"
    }
}

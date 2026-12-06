# libhortayembed.so resolves its entry points by JNI symbol name
# (Java_dev_lyo_hortay_embed_EmbedNative_*), so the class and its native methods keep their names.
-keep class dev.lyo.hortay.embed.EmbedNative { native <methods>; }

cmake_minimum_required(VERSION 3.22.1)
project("hypernpu_llama")

# Optional llama.cpp Vulkan JNI bridge (enabled with -PenableLlamaCpp=true)
# Place llama.cpp source under app/src/main/cpp/llama.cpp to compile with -DGGML_VULKAN=ON

add_library(hypernpu_llama SHARED llama_bridge.cpp)

find_library(log-lib log)
target_link_libraries(hypernpu_llama ${log-lib})

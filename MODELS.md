# Available Preset Models

## Quick Reference
The Local AI plugin now includes 5 popular pre-configured LLM models ready to download:

### 1. **Mistral 7B Q4**
- **Size:** ~4.2 GB
- **Model Quality:** Q4_K_M quantization (good balance of speed & quality)
- **Best For:** General purpose chat, code generation
- **Download Time:** ~5-10 minutes (100 Mbps internet)
- **URL:** https://huggingface.co/TheBloke/Mistral-7B-Instruct-v0.1-GGUF/resolve/main/Mistral-7B-Instruct-v0.1.Q4_K_M.gguf

### 2. **Llama 2 7B Q4**
- **Size:** ~3.8 GB
- **Model Quality:** Q4_K_M quantization
- **Best For:** Code assistance, documentation generation
- **Download Time:** ~5-8 minutes
- **URL:** https://huggingface.co/TheBloke/Llama-2-7B-chat-GGUF/resolve/main/llama-2-7b-chat.Q4_K_M.gguf

### 3. **Orca Mini 3B Q5**
- **Size:** ~2.0 GB
- **Model Quality:** Q5_K_M quantization (higher quality, slower)
- **Best For:** Fast responses, lightweight systems, testing
- **Download Time:** ~2-4 minutes
- **URL:** https://huggingface.co/TheBloke/orca_mini_v3_13b-GGUF/resolve/main/orca-mini-3b.Q5_K_M.gguf

### 4. **Neural Chat 7B Q4**
- **Size:** ~4.1 GB
- **Model Quality:** Q4_K_M quantization
- **Best For:** Conversational AI, IDE assistant tasks
- **Download Time:** ~5-10 minutes
- **URL:** https://huggingface.co/TheBloke/neural-chat-7B-v3-2-GGUF/resolve/main/neural-chat-7b-v3-2.Q4_K_M.gguf

### 5. **Zephyr 7B Q4**
- **Size:** ~4.3 GB
- **Model Quality:** Q4_K_M quantization
- **Best For:** Advanced reasoning, complex queries
- **Download Time:** ~5-10 minutes
- **URL:** https://huggingface.co/TheBloke/zephyr-7B-beta-GGUF/resolve/main/zephyr-7b-beta.Q4_K_M.gguf

## Recommended Setup for First-Time Users
1. Start with **Orca Mini 3B** (fastest, smallest)
2. If you want better quality, try **Mistral 7B** or **Llama 2 7B**
3. For advanced tasks, use **Zephyr 7B**

## System Requirements
- **Minimum RAM:** 8 GB (for 7B models), 4-6 GB (for 3B models)
- **Disk Space:** At least 10 GB free for downloading & storage
- **CPU:** Modern multi-core processor (Intel i7+ / AMD Ryzen 5+)
- **GPU:** Optional but recommended for faster inference

## Custom Models
Don't see a model you want? No problem!
1. Find any GGUF model on [HuggingFace](https://huggingface.co/models?library=gguf)
2. Copy the download link
3. Paste it in the URL field in the Models tab
4. Click Download

## Model Quantization Explained
- **Q4_K_M:** Best balance - ~4GB, fast, good quality (recommended)
- **Q5_K_M:** Better quality - ~5GB, slightly slower
- **Q3_K_M:** Smaller - ~2.5GB, faster but lower quality
- **F16:** Full precision - ~15GB+, very slow, best quality

## Troubleshooting Downloads
- **Download stalled?** Check your internet connection, then click **Download** again (resumes from .part file)
- **Invalid URL?** Make sure the URL points directly to a .gguf file
- **SHA256 mismatch?** Leave SHA256 field empty for now, or find the correct hash on HuggingFace

## More Models to Explore
- [TheBloke HuggingFace](https://huggingface.co/TheBloke) - Extensive GGUF library
- [Mistral AI Official](https://huggingface.co/mistralai)
- [Meta Llama](https://huggingface.co/meta-llama)


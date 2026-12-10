# Third-party components — private Android experiment

This directory is not a public release. In particular, a model's repository license tag is not a blanket permission to redistribute its voice/character assets or a model-embedded APK.

| Component | Role | Upstream |
| --- | --- | --- |
| ONNX Runtime 1.29.0 (MIT) | Android CPU inference | https://github.com/microsoft/onnxruntime |
| Android Gradle Plugin / AndroidX test / desugar_jdk_libs | Build and compatibility tooling; see each artifact's bundled notices | https://source.android.com/ |
| Applio (pinned local revision) | RVC architecture used by the development-only exporter | https://github.com/IAHispano/Applio |
| UVR-MDX-NET-Voc_FT / MDX-Net | Voice/background separation model and architecture | https://github.com/TRvlvr/model_repo / https://github.com/kuielab/mdx-net |
| ContentVec | Speech features | https://github.com/auspicious3000/contentvec |
| RMVPE | Pitch estimation | https://github.com/Dream-High/RMVPE |
| kuwacom RVC models | Personal-use voice weights, not included in source control | https://huggingface.co/kuwacom/RVC-Models |

The exporter reads the installed PC model files and architecture; it does not copy their Python source into this repository. Generated ONNX models remain in `.private/`. Before any distribution, review every component and model's actual license/terms, include required notices, and obtain any necessary voice/character permissions.

The local demo WAV is synthetic speech generated on the development Mac with a quiet synthetic sine tone. It contains no recording of the user's voice.

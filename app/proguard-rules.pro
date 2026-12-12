# Modem Studio ProGuard / R8 rules

# Keep AndroidViewModel constructor used by Compose viewModel()
-keep public class com.modemstudio.app.ui.ModemStudioViewModel {
    public <init>(android.app.Application);
}

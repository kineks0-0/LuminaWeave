import com.openui.compose.*;
import com.openui.intelligentui.*;

class ExportSpec {
    public static void main(String[] args) {
        var library = IntelligentUIKt.getIntelligentUI(OpenUILibrary.Companion);
        System.out.print(OpenUIPromptOptionsKt.specFile(library, PromptOptionsKt.getIntelligentUIPromptOptions()));
    }
}

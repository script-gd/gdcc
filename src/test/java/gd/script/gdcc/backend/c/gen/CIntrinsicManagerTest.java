package gd.script.gdcc.backend.c.gen;

import gd.script.gdcc.backend.c.gen.intrinsic.foriter.CForRangeIterIntrinsic;
import gd.script.gdcc.backend.c.gen.intrinsic.conversion.CIntToFloatIntrinsic;
import gd.script.gdcc.backend.c.gen.intrinsic.coro.CCoroStateRawInitIntrinsic;
import gd.script.gdcc.backend.c.gen.intrinsic.foriter.CForRangeIterRawInitIntrinsic;
import gd.script.gdcc.backend.c.gen.intrinsic.conversion.CVectorIToVectorIntrinsic;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class CIntrinsicManagerTest {
    @Test
    @DisplayName("manager should expose only registered backend intrinsics")
    void managerShouldExposeOnlyRegisteredBackendIntrinsics() {
        var manager = new CIntrinsicManager();

        for (var name : List.of(
                CIntToFloatIntrinsic.NAME,
                CForRangeIterRawInitIntrinsic.NAME,
                CCoroStateRawInitIntrinsic.NAME,
                CForRangeIterIntrinsic.INIT_NAME,
                CForRangeIterIntrinsic.SHOULD_CONTINUE_NAME,
                CForRangeIterIntrinsic.NEXT_NAME,
                CForRangeIterIntrinsic.GET_NAME,
                CVectorIToVectorIntrinsic.VECTOR2I_TO_VECTOR2_NAME,
                CVectorIToVectorIntrinsic.VECTOR3I_TO_VECTOR3_NAME,
                CVectorIToVectorIntrinsic.VECTOR4I_TO_VECTOR4_NAME)) {
            var intrinsic = manager.find(name);
            assertNotNull(intrinsic, name);
            assertEquals(name, intrinsic.name());
        }
        assertNull(manager.find("unknown"));
    }
}
